"""封存的普通十公司日志：实缴对账、交易时间、真实报价与基金经营回报。--after 是不计入流量的已确认起点。"""
import argparse
from collections import Counter
from decimal import Decimal
import hashlib
import json
from pathlib import Path

from audit_ten_company_run import checked_frames, check_policies, closing_book, decode, DAY, patch_field, PERSONAL_ACCOUNT_OPENED, PERSONAL_PROPERTY_REGISTERED, personal_account_openings, personal_property_registrations
from audit_ten_company_settlements import audit as settled

STAGES = {f'ROLE_TRADING_{s}_V1':s for s in ('RESEARCH','TARGET','REVIEW','CONFIRM','CHILD','CHILD_CANCEL','HALT','CANCEL')}
FIELDS = ('timeMillis','exchange','trading','roles','pending','bank','accounts')
PERSONAL_MARKET = 'personal.order.market'
PERSONAL_ORDERS = {'personal.order.limit', PERSONAL_MARKET, 'personal.order.cancel'}
DESK = {'RESEARCHER','PORTFOLIO_MANAGER','RISK_OFFICER','EXECUTION_TRADER'}
MINUTE = 60_000

def open_until(t):
    days, intra = divmod(t,DAY)
    weeks, weekday = divmod(days,7)
    sessions = (weeks*5+min(weekday,5))*240*MINUTE
    if weekday < 5:
        for start in (570,780):
            sessions += max(0,min(intra-start*MINUTE,120*MINUTE))
    return sessions

def phase(t,closed):
    if closed: return 'PERMANENTLY_CLOSED'
    if t//DAY%7>=5: return 'WEEKEND'
    now=t%DAY//MINUTE
    return 'PREOPEN' if now<570 else 'OPEN' if now<690 else 'LUNCH_BREAK' if now<780 else 'OPEN' if now<900 else 'AFTER_CLOSE'

def compact_book(exchange, symbols):
    return {k:v for k,v in closing_book(exchange['orders'],symbols).items()
            if v['bestBid'] is not None or v['bestAsk'] is not None}


def accrue_open_quotes(previous_books, previous_time, time, closed, two_sided):
    """上一确认帧的盘口持续到本帧；只累计交易日历内的开市毫秒。"""
    elapsed = 0 if closed else open_until(time) - open_until(previous_time)
    if elapsed:
        for symbol, book in previous_books.items():
            if book['bestBid'] is not None and book['bestAsk'] is not None:
                two_sided[symbol] += elapsed
    return elapsed


def symbol_behavior(symbols, frames, receipts, native_orders, accounts, fund_accounts, two_sided, founder_grants=()):
    """逐证券核对成交、实际买卖持有人、非空分钟收价与交易所新单。"""
    fills = {symbol: [] for symbol in symbols}
    admitted = {symbol: Counter() for symbol in symbols}
    for frame in frames:
        for trade in frame['trades']:
            fills[trade['symbol']].append(trade)
    for receipt in receipts:
        if not receipt['accepted'] or receipt['kind'] not in ('EXCHANGE_ORDER_V1', 'ROLE_TRADING_CHILD_V1'):
            continue
        order = native_orders.get(receipt['orderId'])
        if order is None or order['taskId'] != receipt['taskId']:
            raise ValueError('受理的新单无法对应交易所原订单')
        account = order['accountId']
        category = 'person' if accounts[account][1] == 'PERSON' else 'other'
        if account in fund_accounts:
            category = 'fund'
        if receipt.get('founderGrantId'):
            category = 'founderRepresentative'
        admitted[order['symbol']][category] += 1
    result = {}
    for symbol, trades in fills.items():
        minute_closes = {}
        for trade in trades:
            minute_closes[trade['timeMillis'] // MINUTE] = trade['price']
        prices = sorted({trade['price'] for trade in trades})
        closes = list(minute_closes.values())
        buyers = sorted({accounts[trade['buyAccountId']][0] for trade in trades})
        sellers = sorted({accounts[trade['sellAccountId']][0] for trade in trades})
        result[symbol] = {
            'fills': len(trades), 'shares': sum(t['quantity'] for t in trades),
            'turnover': sum((t['amount'] for t in trades), Decimal('0.00')),
            'distinctPrices': prices, 'distinctPriceCount': len(prices),
            'buyOwners': buyers, 'sellOwners': sellers, 'buyerCount': len(buyers), 'sellerCount': len(sellers),
            'minutesWithFills': len(closes),
            'minuteCloseChanges': sum(a != b for a, b in zip(closes, closes[1:])),
            'twoSidedOpenMillis': two_sided[symbol],
            'admittedNewOrders': {k: admitted[symbol][k] for k in
                                  (('person','fund','founderRepresentative','other') if founder_grants else ('person','fund','other'))}
        }
    return result

def resolution_times(bank, issuers):
    """按银行原账立案时间及发行登记映射到受停牌影响的证券。"""
    resolutions = decode(bank['stateJson'])['resolutions']
    banks = decode(bank['configJson'])['profile']['banks']
    by_issuer = {banks[key]['partyId']: resolution['openedAtMs'] for key, resolution in resolutions.items()}
    return {symbol: by_issuer[issuer] for symbol, issuer in issuers.items() if issuer in by_issuer}


def complete_minutes(symbols, trade_frames, after, start, end, permanent_close, issuer_halts):
    """只比较同一证券连续开市、均完整且各有成交的相邻整分钟。边界成交保留单列。"""
    fills = {symbol: [] for symbol in symbols}
    missing_start_fills = set()
    for frame in trade_frames:
        for trade in frame['trades']:
            if frame['position'] > after:
                fills[trade['symbol']].append(trade)
            elif trade['timeMillis'] == start:
                missing_start_fills.add(trade['symbol'])

    by_symbol = {}
    for symbol, trades in fills.items():
        stops = [event['timeMillis'] for event in (permanent_close, issuer_halts.get(symbol)) if event]
        end_open = min([end, *stops])
        # 起点若是在整分时刻、同一毫秒已有被 --after 排除的该股成交，该分钟仍不完整。
        first = (start + MINUTE - 1) // MINUTE
        if start % MINUTE == 0 and symbol in missing_start_fills:
            first += 1
        eligible = {m for m in range(first, end_open // MINUTE) if phase(m * MINUTE, False) == 'OPEN'
                    and not (symbol == 'HY1' and 630 <= m < 660)}
        closes = {}
        row = {'eligibleMinutes': len(eligible), 'minutesWithTrades': 0,
               'eligibleAdjacentPairs': sum(m-1 in eligible for m in eligible),
               'comparableAdjacentPairs': 0, 'up': 0, 'down': 0, 'flat': 0,
               'completeMinuteFills': 0, 'completeMinuteShares': 0, 'completeMinuteTurnover': Decimal('0.00'),
               'incompleteMinuteFills': 0, 'incompleteMinuteShares': 0, 'incompleteMinuteTurnover': Decimal('0.00')}
        for trade in trades:
            minute = trade['timeMillis'] // MINUTE
            if minute in eligible:
                closes[minute] = trade['price']
                bucket = 'completeMinute'
            else:
                bucket = 'incompleteMinute'
            row[bucket+'Fills'] += 1
            row[bucket+'Shares'] += trade['quantity']
            row[bucket+'Turnover'] += trade['amount']
        row['minutesWithTrades'] = len(closes)
        for minute, close in closes.items():
            if minute-1 in closes:
                previous = closes[minute-1]
                row['comparableAdjacentPairs'] += 1
                row['up' if close > previous else 'down' if close < previous else 'flat'] += 1
        by_symbol[symbol] = row
    totals = Counter()
    for row in by_symbol.values():
        totals.update(row)
    return {'scope': '登记证券的交易日历、首日 HY1 停牌、交易所永久关闭和已记录的发行人处置。'
                     '逐笔统计按确认帧区间，完整分钟按世界钟 [分钟起点, 下一分钟起点)，不评价个人下单资格和价格带。',
            'permanentClose': permanent_close, 'issuerResolutionHalts': issuer_halts,
            'bySymbol': by_symbol, 'totals': dict(totals)}


def market_request(decision, pending_tasks, owner_id=None):
    matching = [task for task in pending_tasks if task['taskId'] == decision['taskId']]
    if len(matching) != 1:
        raise ValueError('个人市价决定缺少唯一的原委托任务')
    task = matching[0]
    request = decode(task['payload'])
    if (task['kind'], task['dueTimeMillis'], request['type'], request['actorOwnerId']) != (
            'EXCHANGE_ORDER_V1', decision['dueMillis'], 'MARKET', owner_id if owner_id is not None else decision['actor']):
        raise ValueError('个人市价决定与原委托任务不符')
    return request


def attach_market_fill(receipt, decision, orders):
    request = decision['marketRequest']
    if receipt['commandId'] != request['commandId'] or receipt['timeMillis'] != decision['dueMillis']:
        raise ValueError('市价委托回报与原任务不符')
    if not receipt['accepted']:
        return
    actual = orders[receipt['orderId']]
    if (actual['taskId'], actual['type'], actual['accountId'], actual['symbol'], actual['side'], actual['quantity']) != (
            receipt['taskId'], 'MARKET', request['accountId'], request['symbol'], request['side'], request['quantity']):
        raise ValueError('成交或余撤与本人原市价单不符')
    filled, quantity = actual['filled'], actual['quantity']
    if not 0 <= filled <= quantity or actual['status'] != ('FILLED' if filled == quantity else 'CANCELLED'):
        raise ValueError('市价单办结后仍有未登记的余量')
    receipt['filledQuantity'] = filled
    receipt['immediateCancelledQuantity'] = quantity - filled


def attribute_founder_action(decision, request, grants, receipt, native_orders):
    """代理署名与授权逐户对照。受理时的权限以历史登记的实际起止和撤权时间为准。"""
    grant = next((entry for entry in grants if entry['grantId'] == request.get('founderGrantId')), None)
    if (grant is None or decision['actor'] != grant['personPartyId']
            or request.get('representativePerson') != decision['actor'] or request['actorOwnerId'] != grant['ownerId']):
        raise ValueError('受托委托缺少对应的具名人物及财产主体')
    if receipt['accepted']:
        order = native_orders[receipt['orderId']]
        right = ('LIMIT_' + order['side'] if receipt['kind'] == 'EXCHANGE_ORDER_V1' else 'CANCEL')
        end = min(grant['endsAt'], grant['revokedAt']) if grant.get('revokedAt') is not None else grant['endsAt']
        if (not grant['startsAt'] <= receipt['timeMillis'] < end or right not in grant['permissions']
                or order['accountId'] != grant['accountId'] or order['symbol'] != grant['symbol']
                or (right != 'CANCEL' and (order['type'] != 'LIMIT' or order['taskId'] != decision['taskId']))):
            raise ValueError('代理受理回执超出证券、权限或授权期限')
    receipt.update(founderGrantId=grant['grantId'], representativePerson=grant['personPartyId'], principalOwnerId=grant['ownerId'])


def report(path, after, settlement=None):
    if settlement is None: settlement=settled(path)
    digest=hashlib.sha256()
    state={}; scheduled={}; stages=[]; completed=set(); orders=[]; quotes={}
    actual_reads=Counter(); opening_offices=[]; first_quote=None; closing_quotes={}; open_ms=0; start=None; saw_open=False
    refs={}; decision_owners={}; personal={}; founder_tasks={}; two_sided=Counter()
    permanent_close=None; issuer_halts={}
    registrations=[]
    registered_properties={}
    for f in checked_frames(path,digest):
        pos=f['position']; events=f['events']
        patch=decode(next(e['payload'] for e in events if e['type']=='STATE_DELTA_V1'))['patch']
        old_time=state.get('timeMillis',0)
        closed=state['exchange']['closed'] if state else False
        if pos==1:
            opening=decode(f['commandContent'])
            manifest=opening['manifest']
            check_policies(f['runId'],manifest['dataVersions'])
            if manifest['dataVersions'].get('exchange-sessions')!='weekday-hy1-v1': raise ValueError('unrecognized calendar')
            state={k:patch['value'][k] for k in FIELDS}
            registry=decode(next(e['payload'] for e in events if e['type']=='OPENING_REGISTRY_V1'))
            symbols=[s['symbol'] for s in registry['securities']]
            issuers={s['symbol']:s['issuerOrganizationId'] for s in registry['securities']}
            resolution_policy = manifest['dataVersions'].get('issuer-failure')
            if resolution_policy not in (None, 'bank-resolution-halt-v1'):
                raise ValueError('无法核实该发行人处置规则')
            if resolution_policy:
                issuer_halts = {symbol: {'position': pos, 'timeMillis': at, 'source': 'OPENING_BANK_RESOLUTION'}
                                for symbol, at in resolution_times(state['bank'], issuers).items()}
            owner={o['ownerId']:o['kind'] for o in registry['owners']}
            personal_owners={o['partyId']:o['ownerId'] for o in registry['owners'] if o['kind']=='PERSON'}
            accounts={k:(v['ownerId'],owner[v['ownerId']]) for k,v in patch['value']['accounts'].items()}
            fund_accounts={account for mandate in opening['roles']['mandates']
                          if owner[mandate['productOwnerId']]=='PRODUCT' for account in mandate['accountIds']}
            opening_offices=[a for a in state['roles']['access']['appointments'] if a['role'] in DESK]
            refs=patch['value']['decisions']['actionRefs']
        else:
            for k in FIELDS:
                if k in patch['changes']: state[k]=patch_field(state[k],patch['changes'][k])
            dec=patch['changes'].get('decisions',{})
            if dec.get('kind')=='replace': refs=dec['value']['actionRefs']; touched=refs
            else:
                ref_patch=dec.get('changes',{}).get('actionRefs')
                if ref_patch:
                    refs=patch_field(refs,ref_patch)
                    touched=ref_patch['changes'] if ref_patch['kind']=='object' else refs
                else:touched=()
            for action_id in touched:
                ref=refs[action_id]
                if ref['tool'] in PERSONAL_ORDERS and ref['taskId'] not in personal and ref['taskId'] not in founder_tasks:
                    row = dict(ref, scheduledAt=pos, actor=decision_owners[action_id])
                    pending = next((task for task in state['pending'] if task['taskId'] == ref['taskId']), None)
                    payload = decode(pending['payload']) if pending else {}
                    if 'founderGrantId' in payload or 'representativePerson' in payload:
                        row['request'] = payload
                        founder_tasks[ref['taskId']] = row
                        continue
                    if ref['tool'] == PERSONAL_MARKET:
                        row['marketRequest'] = market_request(row, state['pending'], personal_owners[row['actor']])
                    personal[ref['taskId']] = row
        t=state['timeMillis']
        if pos>1 and ('roles' in patch['changes'] or any(e['type']==PERSONAL_PROPERTY_REGISTERED for e in events)):
            for r in personal_property_registrations(f,t,registry,registered_properties,state['roles'].get('personalProperties',{}),state['accounts']):
                personal_owners[r['personPartyId']]=r['ownerId']
        if pos>1 and ('accounts' in patch['changes'] or any(e['type']==PERSONAL_ACCOUNT_OPENED for e in events)):
            for receipt in personal_account_openings(f,t,registry,accounts.keys(),state['accounts'],state['roles']['access']['personAccounts'],registered_properties):
                accounts[receipt['accountId']] = (receipt['ownerId'], 'PERSON')
                registrations.append(receipt)
        if state['exchange']['closed'] and permanent_close is None:
            permanent_close = {'position': pos, 'timeMillis': t, 'source': 'exchange.closed'}
        if pos==max(after,1): start={'position':pos,'timeMillis':t}
        if start and pos>start['position']:
            open_ms+=accrue_open_quotes(closing_quotes,old_time,t,closed,two_sided)
        if pos>=max(after,1):
            saw_open |= phase(t,state['exchange']['closed'])=='OPEN'
            if pos==max(after,1) or 'exchange' in patch.get('changes',{}):
                closing_quotes=compact_book(state['exchange'],symbols)
                if closing_quotes and first_quote is None:first_quote={'position':pos,'timeMillis':t}
                for symbol,book in closing_quotes.items():
                    q=quotes.setdefault(symbol,{'bid':False,'ask':False,'bothAtSameCut':False})
                    bid,ask=book['bestBid'] is not None,book['bestAsk'] is not None
                    q['bid']|=bid;q['ask']|=ask;q['bothAtSameCut']|=bid and ask
        task=None
        for e in events:
            k=e['type']
            if k=='ISSUER_RESOLUTION_HALT_V1':
                halt = decode(e['payload'])
                if not resolution_policy or issuers.get(halt['symbol']) != halt['issuer']:
                    raise ValueError('发行人处置与开局登记证券不符')
                issuer_halts.setdefault(halt['symbol'], {'position': pos, 'timeMillis': t, 'source': k})
            elif k=='DECISION_OPENED_V1':
                for d in decode(e['payload']):decision_owners[d['actionId']]=d['personPartyId']
            elif k=='TASK_COMPLETED_V1': task=decode(e['payload'])
            elif k=='DECISION_ACTION_SCHEDULED_V1':
                s=decode(e['payload'])
                if s.get('kind') in STAGES: scheduled[s['commandId']]=(pos,s)
            elif k=='ROLE_TRADING_REPORT_V1':
                r=decode(e['payload'])
                if r['kind'] not in STAGES:continue
                if not task or (r['position'],r['kind'],r['personPartyId'],r['clientCommandId']) != (
                        pos,task['kind'],task['personPartyId'],task['clientCommandId']):raise ValueError('role task/receipt mismatch')
                source=scheduled.get(task['commandId'])
                if source and source[1]!=task:raise ValueError('scheduled payload differs from completion')
                completed.add(task['commandId'])
                if pos>after:
                    stages.append({'stage':STAGES[r['kind']],'position':pos,'actor':r['personPartyId'],'subject':r['subjectId'],
                       'accepted':r['accepted'],'reason':r['reason'],'taskId':r['taskId'],
                       'modelActionId':task['clientCommandId'] if source else None,'scheduledAt':source[0] if source else None,
                       'terms':{key:value for key,value in decode(task['body']).items() if key in {
                       'sourceResearchId','researchId','targetId','expectedVersion','absoluteTargetQuantity','approved',
                       'maxTotalQuantity','maxChildQuantity','priceLimit','riskRevision','parentId','parentVersion','childId','quantity','limitPrice'}}})
            elif pos>after and k=='EXCHANGE_ORDER_REPORT_V1':
                receipt=decode(e['payload'])
                if receipt['taskId'] in founder_tasks:
                    decision=founder_tasks[receipt['taskId']]
                    receipt['modelActionId']=decision['actionId']
                    # 同一毫秒可先受理、后撤权，权限须取这张回执所在的确认帧。
                    current_orders={o['orderId']:o for o in state['exchange']['orders']}
                    attribute_founder_action(decision,decision['request'],state['roles']['access'].get('founderGrants',[]),
                                             receipt,current_orders)
                orders.append(receipt)
            elif pos>after and k=='INFORMATION_OBSERVATION_V1':
                r=decode(e['payload'])
                if any(a['personPartyId']==r['personPartyId'] and a['role'] in DESK and a['startsAt']<=t<a['endsAt']
                       and (a['revokedAt'] is None or t<a['revokedAt']) for a in state['roles']['access']['appointments']):
                    actual_reads[r['personPartyId']]+=1
    if start is None or after<0 or digest.hexdigest()!=settlement['journalSHA256']: raise ValueError('invalid cutoff or changed archive')
    if resolution_policy and resolution_times(state['bank'], issuers) != {s: h['timeMillis'] for s,h in issuer_halts.items()}:
        raise ValueError('发行人停牌事件与银行原账立案时间不符')
    reports={r['taskId']:r for r in orders}
    for s in stages:
        if s['stage']=='CHILD':
            s['orderReceipt']=reports.get(s['taskId'])
            if s['accepted'] and not (s['orderReceipt'] and s['orderReceipt']['accepted']): raise ValueError('missing exchange admission')
    frames=[f for f in settlement['framesWithTrades'] if f['position']>after]
    pairs={}; actors={}; totals=Counter(); trade_orders={}
    for f in frames:
        for tr in f['trades']:
            buy,sell=accounts[tr['buyAccountId']][0],accounts[tr['sellAccountId']][0]
            amount=dict(fills=1,shares=tr['quantity'],turnover=tr['amount'])
            pair=tuple(sorted([buy,sell]))
            pairs.setdefault(pair,Counter()).update(amount)
            for x,y in sorted({(buy,sell),(sell,buy)}): actors.setdefault(x,{}).setdefault(y,Counter()).update(amount)
            totals.update(amount)
            for side in ('buy','sell'):trade_orders.setdefault(tr[side+'OrderId'],[]).append(tr['tradeId'])
    led=state['trading']['trading']
    grants=state['roles']['access'].get('founderGrants', [])
    book_orders={o['orderId']:o for o in state['exchange']['orders']}
    for order in orders:
        if order['orderId']:
            o=book_orders.get(order['orderId'])
            if o:
                owner_id,owner_kind=accounts[o['accountId']]
                order.update(ownerId=owner_id,ownerKind=owner_kind,orderSide=o['side'],symbol=o['symbol'],cumulativeOrderStatus=o['status'])
        if order['taskId'] in personal:
            decision = personal[order['taskId']]
            order['modelActionId'] = decision['actionId']
            if decision['tool'] == PERSONAL_MARKET:
                attach_market_fill(order, decision, book_orders)
    child_fills=[dict(**c,intervalTradeIds=trade_orders.get(c['orderId'],[])) for c in led['children']]
    concentration={}
    for k in ('fills','shares','turnover'):
        maximum=max((row[k] for row in pairs.values()),default=None)
        concentration[k]=None if maximum is None else {'numerator':maximum,'denominator':totals[k],
                                        'owners':[pair for pair,row in pairs.items() if row[k]==maximum]}
    return {'journalSHA256':digest.hexdigest(),'runId':manifest['runId'],'intervalStart':start,'intervalEnd':{'position':pos,'timeMillis':t},
            **({'personalAccountOpenings':[r for r in registrations if r['position']>after]} if registrations else {}),
            'phaseAtEnd':phase(t,state['exchange']['closed']),'marketOpenMillis':open_ms,'marketOpenedInWindow':saw_open or open_ms>0,
            'quotePresence':quotes,'firstObservedLiveBook':first_quote,'closingNonemptyBooks':closing_quotes,
            'completeMinutes':complete_minutes(symbols,settlement['framesWithTrades'],after,start['timeMillis'],t,
                                               permanent_close,issuer_halts),
            'symbolBehavior':symbol_behavior(symbols,frames,orders,book_orders,accounts,fund_accounts,two_sided,grants),
            'founderGrants':grants,'founderRepresentativeTasks':[dict(r,exchangeReceipt=reports.get(task))
                for task,r in founder_tasks.items() if r['scheduledAt']>after or task in reports],
            'openingFundOffices':opening_offices,'completedReadsByInOfficeDeskPerson':actual_reads,
            'personalModelOrderTasks':[dict(r,exchangeReceipt=reports.get(task)) for task,r in personal.items()
                                       if r['scheduledAt']>after or task in reports],
            'fundStagesInWindow':stages,'fundStageCounts':{s:dict(Counter('accepted' if row['accepted'] else 'rejected' for row in stages if row['stage']==s)) for s in STAGES.values()},
            'unexecutedModelFundSchedules':[{ 'position':p,'actionId':s['clientCommandId'],'stage':STAGES[s['kind']]} for key,(p,s) in scheduled.items() if key not in completed and p>after],
            'closingFundLedger':led,'fundChildOrderFillLinks':child_fills,'exchangeReportsInWindow':orders,'confirmedFillFrames':frames,
            'settledTotals':{k:totals[k] for k in ('fills','shares','turnover')},
            'largestOwnerPairShare':concentration,
            'sameOwnerPairAggregatedAcrossDirections':[{'owners':pair,**v} for pair,v in sorted(pairs.items())],
            'counterpartiesByOwner':actors}

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('journal',type=Path);parser.add_argument('output',type=Path)
    parser.add_argument('--after',type=int,default=0)
    args=parser.parse_args()
    result=report(args.journal,args.after)
    with args.output.open('x',encoding='utf8') as out:json.dump(result,out,indent=2,ensure_ascii=False,default=str)


if __name__ == '__main__':
    main()
