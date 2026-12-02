"""校验个人市价决定的原任务、交易所拒绝及未成交余量。"""
import json
import unittest
from collections import Counter
from decimal import Decimal

from audit_ten_company_market import (MINUTE, PERSONAL_MARKET, PERSONAL_ORDERS, accrue_open_quotes,
                                      attach_market_fill, attribute_founder_action, market_request, symbol_behavior)


class PersonalMarketAttributionTest(unittest.TestCase):
    def setUp(self):
        self.request = dict(commandId="command", actorOwnerId="omar", accountId="HOUSE-OMAR",
                            symbol="CUFE-A", side="BUY", type="MARKET", price=None, quantity=5)
        self.decision = dict(actionId="immediate", actor="omar", taskId="task", dueMillis=1000)
        self.task = dict(taskId="task", dueTimeMillis=1000, kind="EXCHANGE_ORDER_V1",
                         payload=json.dumps(self.request))
        self.receipt = dict(taskId="task", commandId="command", timeMillis=1000, accepted=True,
                            orderId=3, reason="CANCELLED", tradeIds=[1,2])
        self.order = dict(taskId="task", type="MARKET", accountId="HOUSE-OMAR", symbol="CUFE-A",
                          side="BUY", quantity=5, filled=3, status="CANCELLED")

    def test_market_decision_requires_its_own_scheduled_order(self):
        self.assertIn(PERSONAL_MARKET, PERSONAL_ORDERS)
        self.assertEqual(self.request, market_request(self.decision, [self.task]))
        for bad in ([], [self.task, self.task], [dict(self.task, taskId="another-task")],
                    [dict(self.task, dueTimeMillis=1001)], [dict(self.task, kind="EXCHANGE_CANCEL_V1")],
                    [dict(self.task, payload=json.dumps(dict(self.request, actorOwnerId="nina")))]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                market_request(self.decision, bad)

    def test_rejected_order_has_no_execution_or_cancelled_lot(self):
        for reason in ("SESSION_CLOSED", "NO_LIQUIDITY"):
            receipt = dict(self.receipt, accepted=False, orderId=None, reason=reason, tradeIds=[])
            original = dict(receipt)
            attach_market_fill(receipt, dict(self.decision, marketRequest=self.request), {})
            self.assertEqual(original, receipt)

    def test_fills_and_cancelled_remainder_come_from_the_native_order(self):
        for qty, status, cancelled in ((3, "CANCELLED", 2), (5, "FILLED", 0)):
            receipt = dict(self.receipt)
            attach_market_fill(receipt, dict(self.decision, marketRequest=self.request),
                               {3:dict(self.order, filled=qty, status=status)})
            self.assertEqual((qty, cancelled), (receipt["filledQuantity"], receipt["immediateCancelledQuantity"]))
            self.assertEqual([1, 2], receipt["tradeIds"])
        for bad in (dict(self.order, taskId="other"), dict(self.order, accountId="INV"),
                    dict(self.order, type="LIMIT"), dict(self.order, quantity=8), dict(self.order, status="OPEN")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                attach_market_fill(dict(self.receipt), dict(self.decision, marketRequest=self.request), {3:bad})
        with self.assertRaises(ValueError):
            attach_market_fill(dict(self.receipt, commandId="another-command"),
                               dict(self.decision, marketRequest=self.request), {3:self.order})


class SymbolBehaviorTest(unittest.TestCase):
    def test_founder_decision_belongs_to_its_registered_principal_only(self):
        grant = dict(grantId='G',personPartyId='judy',ownerId='org',accountId='acc',symbol='MV1',
                     startsAt=10,endsAt=30,revokedAt=20,permissions=['LIMIT_SELL','CANCEL'])
        decision = dict(actor='judy',taskId='t')
        request = dict(actorOwnerId='org',founderGrantId='G',representativePerson='judy')
        order = dict(accountId='acc',symbol='MV1',type='LIMIT',side='SELL',taskId='t')
        receipt = dict(accepted=True,timeMillis=19,orderId=1,taskId='t',kind='EXCHANGE_ORDER_V1')
        attribute_founder_action(decision,request,[grant],receipt,{1:order})
        totals = symbol_behavior(['MV1'],[],[receipt],{1:order},{'acc':('org','ORGANIZATION')},set(),Counter(),[grant])
        self.assertEqual({'person':0,'fund':0,'founderRepresentative':1,'other':0},totals['MV1']['admittedNewOrders'])
        for bad_order, at, actor in [(dict(order,side='BUY'),19,'judy'),(order,20,'judy'),
                                     (dict(order,symbol='HY1'),19,'judy'),(order,19,'alice')]:
            with self.subTest(bad_order=bad_order,at=at,actor=actor), self.assertRaises(ValueError):
                attribute_founder_action(dict(decision,actor=actor),request,[grant],dict(receipt,timeMillis=at),{1:bad_order})
        denied = dict(receipt,timeMillis=20,accepted=False,orderId=None)
        attribute_founder_action(decision,request,[grant],denied,{})
        self.assertEqual('org',denied['principalOwnerId'])

    def test_quote_duration_uses_previous_book_and_only_open_session_time(self):
        books = {'A': {'bestBid': 9, 'bestAsk': 11}, 'B': {'bestBid': None, 'bestAsk': 10}}
        durations = Counter()
        # 11:29 至 13:01 的开市时间是两分钟，随后同一时点的簿变没有时长。
        self.assertEqual(2*MINUTE, accrue_open_quotes(books, 689*MINUTE, 781*MINUTE, False, durations))
        self.assertEqual(0, accrue_open_quotes(books, 781*MINUTE, 781*MINUTE, False, durations))
        self.assertEqual(0, accrue_open_quotes(books, 781*MINUTE, 900*MINUTE, True, durations))
        self.assertEqual(MINUTE, accrue_open_quotes({}, 781*MINUTE, 782*MINUTE, False, durations))
        self.assertEqual({'A': 2*MINUTE}, durations)

    def test_nonempty_minute_closes_prices_and_owners_are_per_symbol(self):
        accounts = {'a1': ('alice', 'PERSON'), 'a2': ('alice', 'PERSON'), 'b': ('bob', 'PERSON')}
        def fill(symbol, minute, price, buyer):
            price = Decimal(price)
            return dict(symbol=symbol,timeMillis=minute*MINUTE,price=price,quantity=2,
                        amount=price*2,buyAccountId=buyer,sellAccountId='b')
        frames = [{'trades': [fill('A',0,'9.00','a1'), fill('A',0,'10.00','a2')]},
                  {'trades': [fill('B',1,'20.00','a1')]},
                  {'trades': [fill('A',3,'10.00','a2')]}, {'trades': [fill('A',4,'12.00','a1')]}]
        result = symbol_behavior(['A','B','C'],frames,[],{},accounts,set(),Counter())
        a = result['A']
        self.assertEqual((4,8,Decimal('82.00')), (a['fills'],a['shares'],a['turnover']))
        self.assertEqual((3,3,1), (a['distinctPriceCount'],a['minutesWithFills'],a['minuteCloseChanges']))
        self.assertEqual((['alice'],['bob'],1,1), (a['buyOwners'],a['sellOwners'],a['buyerCount'],a['sellerCount']))
        self.assertEqual((0,0), (result['B']['minuteCloseChanges'],result['C']['fills']))

    def test_admitted_new_orders_use_origin_task_and_fund_mandate(self):
        accounts = {'a': ('alice','PERSON'), 'f': ('portfolio','PRODUCT'), 'o': ('outside','ORGANIZATION')}
        orders = {i:dict(taskId=str(i),accountId=account,symbol='A')
                  for i,account in enumerate(accounts,1)}
        def receipt(order, kind='EXCHANGE_ORDER_V1', accepted=True):
            return dict(kind=kind,orderId=order,taskId=str(order),accepted=accepted)
        receipts = [receipt(1),receipt(2,'ROLE_TRADING_CHILD_V1'),receipt(3),
                    receipt(None,accepted=False),receipt(1,'EXCHANGE_CANCEL_V1'),
                    receipt(None,'ROLE_TRADING_CHILD_CANCEL_V1')]
        result = symbol_behavior(['A','B'],[],receipts,orders,accounts,{'f'},Counter())
        self.assertEqual({'person':1,'fund':1,'other':1},result['A']['admittedNewOrders'])
        self.assertEqual(0,result['A']['fills'])
        self.assertEqual({'person':0,'fund':0,'other':0},result['B']['admittedNewOrders'])
        with self.assertRaises(ValueError):
            symbol_behavior(['A'],[],[dict(receipt(1),taskId='cancel')],orders,accounts,{'f'},Counter())


if __name__ == "__main__":
    unittest.main()
