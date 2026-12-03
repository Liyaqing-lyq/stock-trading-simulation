"""只读复算十公司普通紧凑日志中的现金、成交、阅读与决定回执，按实验日输出。"""
import argparse
from collections import Counter
from decimal import Decimal
import gzip
import hashlib
import json
from pathlib import Path
import struct

DAY = 86_400_000
FIELDS = ("accounts", "timeMillis")
READ = "INFORMATION_OBSERVATION_V1"
TRADE = "EXCHANGE_TRADE_V1"
ORDER = "EXCHANGE_ORDER_REPORT_V1"
PERSONAL_ACCOUNT_OPENED = "PERSONAL_SECURITIES_ACCOUNT_OPENED_V1"
PERSONAL_PROPERTY_REGISTERED = "PERSONAL_PROPERTY_REGISTERED_V1"
LABOR_PERSONAL_CAPITAL_FLOW = "LABOR_PERSONAL_CAPITAL_FLOW_V1"


READING_POLICY = {"document-reading-clock": "body-pacing-300-v1"}
GOVERNANCE_POLICIES = {**READING_POLICY, "editorial-template-guide": "office-source-map-keys-v1",
                       "issuer-period-metrics": "operating-evidence-v1"}
DRAFT_POLICIES = {**GOVERNANCE_POLICIES, "editorial-draft-visibility": "submitted-document-v1"}
PERSONAL_POLICIES = {**DRAFT_POLICIES, "crisis-office-objectives": "active-appointments-v1",
                     "personal-note-contract": "explicit-note-reference-v1",
                     "decision-envelope-guide": "typed-review-fields-v1"}
INTERVIEW_POLICIES = {**PERSONAL_POLICIES, "interview-action-feedback": "bound-coordination-v1",
                      "social-action-feedback": "bound-message-v1", "periodic-action-feedback": "bound-period-result-v1"}
MEETING_POLICIES = {**INTERVIEW_POLICIES, "periodic-meeting-view": "readable-period-material-v1"}
DIGITAL_POLICIES = {**MEETING_POLICIES, "digital-cessation": "board-wind-down-v1"}
FEEDBACK_POLICIES = {**DIGITAL_POLICIES, "editorial-review-feedback": "private-revision-reading-v1",
                     "interview-window-basis": "execution-clock-v1", "web-person-takeover": "marked-branch-v1"}
PERSONAL_NEWS_POLICIES = {**FEEDBACK_POLICIES, "personal-news-ranking": "visible-interest-v1",
                          "news-exploration-slot": "4", "market-session-wake": "role-exposure-choice-v1",
                          "media-subscriptions": "consented-interview-delivery-v1", "cross-border-editing": "dual-clock-editing-v1",
                          "pharma-licensing": "approved-use-contract-v1", "hydro-inflow-path": "finite-1080d-v1"}
INTERVIEW_AUTONOMY_POLICIES = {**PERSONAL_NEWS_POLICIES, "interview-autonomy": "active-session-turn-v1"}
ISSUER_DECISIONS_POLICIES = {**INTERVIEW_AUTONOMY_POLICIES, "issuer-decisions": "engineering-cash-dividend-v1",
                            "personal-market-orders": "immediate-unfilled-cancel-v1"}
MEDIA_FOLLOWUP_POLICIES = {**ISSUER_DECISIONS_POLICIES, "media-withdrawal": "published-version-notice-v1",
                          "media-work-calendar": "finite-business-shifts-v1",
                          "personal-attention": "weekday-duty-windows-v1",
                          "dividend-claims": "holder-and-issuer-followup-v1"}
BANK_LOSS_POLICIES = {**MEDIA_FOLLOWUP_POLICIES, "bank-loan-loss": "manager-impair-writeoff-v1",
                      "material-information-trading": "issuer-disclosure-window-v1",
                      "customer-personal-tools": "personal-communication-v1"}
BELIEF_CONTRACT_POLICIES = {**BANK_LOSS_POLICIES, "personal-belief-contract": "visible-orders-evidence-v1"}
INTERVIEW_TIME_POLICIES = {**BELIEF_CONTRACT_POLICIES, "interview-time-contract": "effective-window-reading-floor-v1"}
DIVIDEND_AMENDMENT_POLICIES = {**INTERVIEW_TIME_POLICIES, "issuer-dividend-amendments": "board-correction-before-record-v1"}
ONSITE_CLOCK_POLICIES = {**DIVIDEND_AMENDMENT_POLICIES, "onsite-decision-clock": "observed-action-completion-v1",
                        "personal-discovery-catalog": "bounded-catalog-search-pages-v1",
                        "personal-participant-history": "bounded-personal-history-v1"}
CRISIS_ARGUMENTS_POLICIES = {**ONSITE_CLOCK_POLICIES, "crisis-action-arguments": "operation-specific-line-identity-v1",
                           "board-research-arguments": "action-and-evidence-reference-v1"}
AGGREGATOR_EVIDENCE_POLICIES = {**CRISIS_ARGUMENTS_POLICIES, "aggregator-evidence": "read-published-stories-only-v1"}
ROLE_ARGUMENTS_POLICIES = {**AGGREGATOR_EVIDENCE_POLICIES, "role-tool-arguments": "conditional-fields-and-readable-errors-v1",
                          "public-post-review-wake": "defer-catalog-count-with-post-v1"}
EXACT_DECIMAL_POLICIES = {**ROLE_ARGUMENTS_POLICIES, "decision-argument-decimals": "exact-json-decimal-v1"}
EDITORIAL_SOURCE_POLICIES = {**EXACT_DECIMAL_POLICIES, "editorial-source-accounting": "registered-origin-groups-v1"}
BOARD_AUDIENCE_POLICIES = {**EDITORIAL_SOURCE_POLICIES, "board-material-audience": "eligible-seats-at-registration-v1",
                          "bank-resolution-payments": "beneficiary-claims-v1"}
OPENING_POLICIES = {"web-ten-company-autonomy-v2": {}, "web-ten-company-autonomy-v3": READING_POLICY,
                    "web-ten-company-autonomy-v4": GOVERNANCE_POLICIES, "web-ten-company-autonomy-v5": DRAFT_POLICIES,
                    "web-ten-company-autonomy-v6": PERSONAL_POLICIES, "web-ten-company-autonomy-v7": INTERVIEW_POLICIES,
                    "web-ten-company-autonomy-v8": MEETING_POLICIES, "web-ten-company-autonomy-v9": DIGITAL_POLICIES,
                    "web-ten-company-autonomy-v10": FEEDBACK_POLICIES,
                    "web-ten-company-autonomy-v11": PERSONAL_NEWS_POLICIES,
                    "web-ten-company-autonomy-v12": INTERVIEW_AUTONOMY_POLICIES,
                    "web-ten-company-autonomy-v13": ISSUER_DECISIONS_POLICIES,
                    "web-ten-company-autonomy-v14": MEDIA_FOLLOWUP_POLICIES,
                    "web-ten-company-autonomy-v15": BANK_LOSS_POLICIES,
                    "web-ten-company-autonomy-v16": BELIEF_CONTRACT_POLICIES,
                    "web-ten-company-autonomy-v17": INTERVIEW_TIME_POLICIES,
                    "web-ten-company-autonomy-v18": DIVIDEND_AMENDMENT_POLICIES,
                    "web-ten-company-autonomy-v19": ONSITE_CLOCK_POLICIES,
                    "web-ten-company-autonomy-v20": CRISIS_ARGUMENTS_POLICIES,
                    "web-ten-company-autonomy-v21": AGGREGATOR_EVIDENCE_POLICIES,
                    "web-ten-company-autonomy-v22": ROLE_ARGUMENTS_POLICIES,
                    "web-ten-company-autonomy-v23": EXACT_DECIMAL_POLICIES,
                    "web-ten-company-autonomy-v24": EDITORIAL_SOURCE_POLICIES,
                    "web-ten-company-autonomy-v25": BOARD_AUDIENCE_POLICIES}


def check_policies(run_id, data_versions):
    expected = OPENING_POLICIES[run_id]
    actual = {k: data_versions[k] for k in BOARD_AUDIENCE_POLICIES if k in data_versions}
    if data_versions.get("branch-profile-run") != run_id or actual != expected:
        raise ValueError("原生开局声明的政策与该版运行身份不符")


def decode(raw):
    return json.loads(raw, parse_float=Decimal)


def checked_opening(frame):
    """三种审计均依据已确认开局命令、唯一清单事件及该版冻结策略。"""
    run_id = frame["runId"]
    records = [e["payload"] for e in frame["events"] if e["type"] == "RUN_MANIFEST_V1"]
    if run_id not in OPENING_POLICIES or frame["position"] != 1 or records != [frame["commandContent"]]:
        raise ValueError("标准十公司首帧清单与已确认开局命令不符")
    command = decode(records[0])
    if command["manifest"]["runId"] != run_id:
        raise ValueError("首帧运行与清单身份不符")
    check_policies(run_id, command["manifest"]["dataVersions"])
    return command


def checked_loan_loss(kind, request, receipt, before, after, profile, contracts):
    """按借款人、真实总账及合同期次核对已接受的计提、核销与还本。"""
    bank, borrower = request["bankKey"], request["customerKey"]
    if not request["loanId"] or not receipt or kind != request["kind"]:
        raise ValueError("贷款损失缺少原合同或请求")
    parts = dict(field.split("=", 1) for field in receipt.split(";"))
    loan = contracts.get(request["loanId"])
    if loan is None or (loan["bankKey"], loan["borrowerKey"]) != (bank, borrower) or not loan.get("trancheId"):
        raise ValueError("原合同与银行、借款人或期次不符")
    if kind != "LOAN_IMPAIR" and parts.get("tranche") != loan["trancheId"]:
        raise ValueError("回执指向另一贷款期次")
    amount = Decimal(parts["amount"])
    if amount <= 0 or amount != Decimal(str(request["amount"])):
        raise ValueError("办理金额与贷款请求不符")
    previous, current = before["glByBank"][bank], after["glByBank"][bank]
    def delta(account):
        return current.get(account, 0) - previous.get(account, 0)
    bucket = profile["buckets"][borrower]
    reserve = delta("RESERVE")
    deposit = delta(profile["parties"][borrower]["depositGl"])
    provision = -delta(bucket["llpGl"])
    onbook = delta(bucket["loanGl"])
    expense, recovered = delta("IMPAIR"), -delta("RECOVERY")
    loan_key = f"L|{len(bank)}:{bank}|{len(borrower)}:{borrower}"
    def principal(book):
        tranches = book["loans"].get(loan_key, {}).get("tranches", [])
        match = next((t for t in tranches if t["trancheId"] == loan["trancheId"]), {})
        return tuple(match.get(k, 0) for k in ("contract", "onbook", "writtenOff"))
    face, book, memo = (b - a for a, b in zip(principal(before), principal(after)))
    if kind == "LOAN_IMPAIR":
        if parts.get("bucket") != borrower or (reserve, deposit, onbook, provision, expense, recovered, face, book, memo) != (0, 0, 0, amount, amount, 0, 0, 0, 0):
            raise ValueError("计提与借款人拨备、费用或未还本金不符")
        return {"loanImpairmentAdded": amount}
    if kind == "LOAN_WRITE_OFF":
        if (reserve, deposit, onbook, provision, expense, recovered, face, book, memo) != (0, 0, -amount, -amount, 0, 0, 0, -amount, amount):
            raise ValueError("核销与原期次、备查债权或拨备不符")
        return {"loanPrincipalWrittenOff": amount}
    if kind != "LOAN_REPAY":
        raise ValueError("未登记的贷款损失动作")
    release = Decimal(parts.get("provisionReleased", "0"))
    if (reserve, deposit, face, book, memo, expense, provision) != (0, amount, -amount, onbook, -recovered, -release, -release) or (
            recovered != Decimal(parts.get("recovery", "0")) or recovered < 0 or release < 0 or onbook != recovered - amount):
        raise ValueError("还本金、核销收回、存款或拨备转回不符")
    return {"repaidPrincipal": amount, "writtenOffPrincipalRecovered": recovered, "loanProvisionReleased": release}


def checked_loan_receipt(frame, result, before, after, profile, contracts, cash_unchanged, seen):
    """将原业务请求、前端命令与银行回执逐一关联；已办理请求的回执不重复计流量。"""
    task_event, = [e for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"]
    task = decode(task_event["payload"])
    req = decode(task["requestJson"])
    request_id = req["requestId"]
    if (not request_id or task_event["eventId"] != "task-completed:" + result["taskId"]
            or task["commandId"] != result["commandId"] or task["personPartyId"] != result["personPartyId"]
            or result["position"] != frame["position"] or any(req[k] != result[k] for k in ("kind", "bankKey", "customerKey"))
            or not cash_unchanged):
        raise ValueError("贷款回执、原业务请求或同帧现金不符")
    entry = {k: result[k] for k in ("position", "atMillis", "kind", "bankKey", "customerKey", "personPartyId", "accepted", "reason")}
    entry.update(loanId=req["loanId"], requestId=request_id)
    proof = result["receipt"]
    if result["reason"] == "COMMAND_ID_CONFLICT" and proof:
        raise ValueError("业务编号冲突回执夹带另一笔业务内容")
    replayed = "replayed=true" in proof.split(";")
    same_balances = (before["glByBank"], before["loans"]) == (after["glByBank"], after["loans"])
    previous = seen.get(request_id)
    if replayed:
        if (previous is None or not same_balances or previous["request"] != req or previous["person"] != result["personPartyId"]
                or previous["accepted"] != result["accepted"] or previous["reason"] != result["reason"]
                or previous["receipt"] != ";".join(x for x in proof.split(";") if x != "replayed=true")):
            raise ValueError("重复贷款回执与首次原件或实际余额不符")
        entry.update(replayed=True, originalPosition=previous["position"])
        return entry, {}
    if previous is None:
        seen[request_id] = {"request": req, "person": result["personPartyId"], "position": frame["position"],
                            "receipt": proof, "accepted": result["accepted"], "reason": result["reason"]}
    elif result["accepted"]:
        raise ValueError("同一银行业务请求被再次作为新业务受理")
    amounts = {}
    if result["accepted"]:
        amounts = checked_loan_loss(result["kind"], req, proof, before, after, profile, contracts)
    elif not same_balances:
        raise ValueError("被拒贷款改变了总账或借款人本金")
    entry.update(amounts)
    return entry, amounts


def checked_frames(source, file_digest):
    previous = 0
    with source.open("rb") as stream:
        while header := stream.read(8):
            if len(header) != 8:
                raise ValueError("未封存的帧头")
            length, check = struct.unpack(">ii", header)
            if check != ~length:
                raise ValueError("帧头校验失败")
            payload_length = length & 0x7fffffff
            payload = stream.read(payload_length)
            checksum = stream.read(32)
            if len(payload) != payload_length or hashlib.sha256(payload).digest() != checksum:
                raise ValueError("帧未完整或内容摘要不符")
            file_digest.update(header)
            file_digest.update(payload)
            file_digest.update(checksum)
            frame = decode(gzip.decompress(payload) if length < 0 else payload)
            if previous == 0 and frame.get("commandId") == "__branch__":
                origin = decode(frame["commandContent"])["branch"]
                if origin["kind"] == "GOD_TAKEOVER":
                    raise ValueError("人工接管分支应单列，不计入普通全员自然样本")
                raise ValueError("该档从父运行的确认点派生，需使用其封存父前缀复核分支")
            if frame["position"] != previous + 1:
                raise ValueError("需要从开局起连续的完整日志")
            previous += 1
            yield frame


def patch_field(before, patch):
    kind = patch["kind"]
    if kind == "same":
        return before
    if kind == "replace":
        return patch["value"]
    if kind == "array" and isinstance(before, list):
        length = patch["length"]
        if not 0 <= length <= len(before) + len(patch["changes"]):
            raise ValueError("数组差量长度不合法")
        if any(str(i) not in patch["changes"] for i in range(len(before), length)):
            raise ValueError("新增订单数组缺少对应值")
        after = before[:length] + [None] * max(0, length - len(before))
        for key, change in patch["changes"].items():
            index = int(key)
            if str(index) != key or not 0 <= index < length:
                raise ValueError("数组差量下标越界")
            after[index] = patch_field(after[index], change)
        return after
    if kind != "object" or not isinstance(before, dict):
        raise ValueError("状态差量类型错误")
    for key in patch["removed"]:
        del before[key]
    for key, change in patch["changes"].items():
        before[key] = patch_field(before.get(key), change)
    return before


def opening_people(registry, accounts, lots):
    persons = {p["partyId"] for p in registry["parties"] if p["kind"] == "PERSON"}
    # 与标准十公司 WorldRuntime.systemPublisherOnly 相同。
    publishers = persons & {"research-system"}
    owners = {o["ownerId"]: o["partyId"] for o in registry["owners"] if o["kind"] == "PERSON"}
    portfolios = {}
    natural = persons - publishers
    for account_id, account in accounts.items():
        owner = owners.get(account["ownerId"])
        if owner not in natural:
            continue
        owned = [lot for lot in lots if lot["accountId"] == account_id and lot["remaining"] > 0]
        if account["cash"] == 0 and not owned:
            continue
        shares = Counter()
        for lot in owned:
            shares[lot["symbol"]] += lot["remaining"]
        row = portfolios.setdefault(owner, {})
        row[account_id] = {"cash": account["cash"], "source": account["source"],
                           "shares": shares,
                           "shareCost": sum((lot["remaining"] * lot["costPrice"] for lot in owned), Decimal(0))}
    return {"naturalPersons": sorted(natural), "systemPublishers": sorted(publishers),
            "initiallyFundedPersonalPortfolios": portfolios}


def closing_book(orders, symbols):
    book = {symbol: {"BUY": {}, "SELL": {}} for symbol in symbols}
    for order in orders:
        if order["status"] == "ACTIVE":
            remaining = order["quantity"] - order["filled"]
            if order["type"] != "LIMIT" or remaining <= 0:
                raise ValueError("簿上出现不能挂存的订单")
            levels = book[order["symbol"]][order["side"]]
            price = order["limitPrice"]
            levels[price] = levels.get(price, 0) + remaining
    close = {}
    for symbol, sides in book.items():
        bid = max(sides["BUY"], default=None)
        ask = min(sides["SELL"], default=None)
        close[symbol] = {"bestBid": bid, "bestBidQuantity": sides["BUY"].get(bid, 0),
                         "bestAsk": ask, "bestAskQuantity": sides["SELL"].get(ask, 0),
                         "totalBuyQuantity": sum(sides["BUY"].values()), "totalSellQuantity": sum(sides["SELL"].values())}
    return close


def check_trade_orders(trades, reports, orders):
    referenced = [trade_id for report in reports for trade_id in report["tradeIds"]]
    if Counter(t["tradeId"] for t in trades) != Counter(referenced) or len(set(referenced)) != len(referenced):
        raise ValueError("成交与同帧订单回报未逐笔对应")
    if not trades:
        return
    by_order = {order["orderId"]: order for order in orders}
    incoming = {trade_id: report["orderId"] for report in reports for trade_id in report["tradeIds"] if report["accepted"]}
    for t in trades:
        buy, sell = by_order[t["buyOrderId"]], by_order[t["sellOrderId"]]
        if (buy["side"] != "BUY" or sell["side"] != "SELL" or
                not buy["symbol"] == sell["symbol"] == t["symbol"] or
                buy["accountId"] != t["buyAccountId"] or sell["accountId"] != t["sellAccountId"]):
            raise ValueError("成交证券、方向或账户与原订单不符")
        maker, taker = sorted((buy, sell), key=lambda order: order["sequence"])
        if (incoming.get(t["tradeId"]) != taker["orderId"] or maker["sequence"] == taker["sequence"]
                or maker["type"] != "LIMIT" or maker["limitPrice"] != t["price"]):
            raise ValueError("成交与主动单回报或被动方挂价不符")


def checked_reread(frame, raw, observed, now, read_ids):
    """复读返回本人该文该版首次经验；另由本帧新完成的阅读任务和回执证明本次工时。"""
    first_id = observed["readId"]
    digest = hashlib.sha256(raw.encode("utf8")).hexdigest()
    if first_id not in read_ids and observed["completedAt"] == now:
        read_ids[first_id] = digest
        return False
    if read_ids.get(first_id) != digest or observed["completedAt"] > now:
        raise ValueError("阅读经验时间或原文与首次确认不符")
    tasks = [decode(e["payload"]) for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"]
    reports = [decode(e["payload"]) for e in frame["events"] if e["type"] == "INFORMATION_REPORT_V1"]
    if len(tasks) != 1 or len(reports) != 1:
        raise ValueError("复读缺少唯一的完成任务和信息回执")
    task, report = tasks[0], reports[0]
    new_id = task["readId"]
    task_id = "read:" + new_id
    if (new_id in read_ids or frame["commandId"] != "task:" + task_id or frame["result"] != "COMPLETED"
            or any(task[k] != observed[k] for k in ("personPartyId", "docId", "version"))
            or (report["kind"], report["taskId"], report["commandId"], report["subjectId"], report["readerPartyId"],
                report["accepted"], report["reason"], report["position"], report["timeMillis"]) !=
               ("INFORMATION_COMPLETE_READ_V1", task_id, task["commandId"], new_id, observed["personPartyId"],
                True, "COMPLETED", frame["position"], now)):
        raise ValueError("复读任务、读者、文号版本或完成时点与回执不符")
    read_ids[new_id] = None  # 重读任务已经计过，保留首次经验摘要。
    return True


DIVIDEND_STAGES = {
    "GOVERNANCE_DIVIDEND_PROPOSAL_V1": "PROPOSED", "GOVERNANCE_DIVIDEND_IMPLEMENT_V1": "AUTHORIZED",
    "DIVIDEND_REGISTER_V1": "REGISTERED", "DIVIDEND_BOOK_EX_V1": "EX_BOOKED",
    "DIVIDEND_SETTLE_V1": "SETTLED", "DIVIDEND_IMPAIR_V1": "IMPAIRMENT"
}


def dividend_board_receipt(frame, now, meetings):
    for event in frame["events"]:
        if event["type"] != "ENGINEERING_REPORT_V1":
            continue
        report = decode(event["payload"])
        if report["companyPartyId"] != "eng-a" or report["kind"] != "ENGINEERING_BOARD_V1":
            continue
        task = decode(frame["commandContent"])
        meeting, action = task["meetingId"], task["action"]
        if action == "CONVENE_DIVIDEND":
            if report["accepted"]:
                meetings.add(meeting)
        elif meeting not in meetings or action not in ("VOTE", "CLOSE"):
            continue
        if ((report["commandId"], report["timeMillis"],report["position"]) != (task["commandId"],now,frame["position"])
                or task["companyPartyId"] != "eng-a" or frame["result"] != ("ACCEPTED" if report["accepted"] else "REJECTED")
                or [e["payload"] for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"
                    and e["eventId"] == "task-completed:" + report["taskId"]] != [frame["commandContent"]]):
            raise ValueError("分红会议、表决任务或时点与业务回执不符")
        return {"issuer":"eng-a","stage":"BOARD_"+action,"meetingId":meeting,
                "personPartyId":task["personPartyId"],"seatId":task["seatId"],"vote":task["vote"],**report}
    return None


def dividend_followup_context(opening, registry):
    board = opening["engineering"]["boards"]["eng-a"]["board"]["charter"]
    chair, = [s["partyId"] for s in board["seats"] if s["seatId"] == board["chairSeatId"]]
    people = {r["ownerId"]:r["partyId"] for r in registry["owners"] if r["kind"] == "PERSON"}
    holders = {k:(v["ownerId"],people[v["ownerId"]]) for k,v in opening["accounts"].items() if v["ownerId"] in people}
    return {"chair":chair,"holders":holders,"failures":{},"scheduled":{}}


def personal_property_registrations(frame, now, registry, confirmed, current, accounts):
    """按生效帧核实新增财产主体。开局人物与已登记主体账均保持各自的历史含义。"""
    stamps = [e for e in frame["events"] if e["type"] == PERSONAL_PROPERTY_REGISTERED]
    receipts = [decode(e["payload"]) for e in stamps]
    if not receipts and not confirmed and not current:
        return []
    if any(current.get(person) != prior for person, prior in confirmed.items()):
        raise ValueError("已确认的个人财产主体从记录中删除或改写")
    added = current.keys() - confirmed.keys()
    if len(receipts) != len(added) or {r["personPartyId"] for r in receipts} != added:
        raise ValueError("逐人登记与该帧原生身份回执不符")
    if not receipts:
        return []
    tasks = [e for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"]
    if len(receipts) != 1 or len(tasks) != 1 or not frame["commandId"].startswith("task:"):
        raise ValueError("个人财产登记缺少唯一的本人到期任务")
    task = decode(tasks[0]["payload"])
    if (tasks[0]["eventId"] != "task-completed:" + frame["commandId"][5:] or tasks[0]["payload"] != frame["commandContent"]
            or frame["result"] != "PERSONAL_PROPERTY_REGISTERED" or task["personPartyId"] != receipts[0]["personPartyId"]
            or task["observedMillis"] >= now or stamps[0]["eventId"] != "property-registration:" + task["personPartyId"]):
        raise ValueError("登记身份或确认时间与本人原始申请不同")
    people = {p["partyId"] for p in registry["parties"] if p["kind"] == "PERSON"}
    original_owners = {o["ownerId"] for o in registry["owners"]}
    already_owned = {o["partyId"] for o in registry["owners"] if o["kind"] == "PERSON"}
    for r in receipts:
        who, owner = r["personPartyId"], r["ownerId"]
        if (frame["runId"] != "web-ten-company-autonomy-v25" or r != current[who]
                or r["position"] != frame["position"] or r["timeMillis"] != now or frame["position"] <= 1
                or who not in people or who == "research-system" or who in already_owned
                or owner != "person-property:" + who or owner in original_owners
                or any(a["ownerId"] == owner for a in accounts.values())):
            raise ValueError("本人财产登记与原有身份、零资产或确认时点不符")
    confirmed.update((r["personPartyId"], r.copy()) for r in receipts)
    return receipts


def personal_account_openings(frame, now, registry, previous_ids, accounts, person_accounts, registrations=None):
    """把本人开户事件与当帧新增的零余额账户、原有财产主体及授权逐一核对。"""
    receipts = [decode(e["payload"]) for e in frame["events"] if e["type"] == PERSONAL_ACCOUNT_OPENED]
    added = accounts.keys() - previous_ids
    ids = [r["accountId"] for r in receipts]
    if previous_ids - accounts.keys() or set(ids) != added or len(ids) != len(added):
        raise ValueError("开户原始回执与现金账户增减不同")
    if not receipts:
        return receipts
    owners = {o["ownerId"]: o["partyId"] for o in registry["owners"] if o["kind"] == "PERSON"}
    owners.update({r["ownerId"]: who for who, r in (registrations or {}).items()})
    for receipt in receipts:
        account, owner, person = (receipt[k] for k in ("accountId", "ownerId", "personPartyId"))
        bindings = [(a["accountId"], a["personPartyId"]) for a in person_accounts
                    if a["accountId"] == account or a["personPartyId"] == person]
        if (frame["runId"] != "web-ten-company-autonomy-v25" or receipt["position"] != frame["position"]
                or receipt["timeMillis"] != now or account != "PERSON-SEC-" + person
                or person == "research-system" or owners.get(owner) != person or bindings != [(account, person)]
                or accounts[account]["ownerId"] != owner or accounts[account]["cash"] != 0):
            raise ValueError("本人零资产开户与登记身份、权限、现金或时点不同")
    return receipts


def track_dividend_decisions(events, context):
    for event in events:
        if event["type"] == "DECISION_ACTION_SCHEDULED_V1":
            task = decode(event["payload"])
            if task.get("decisionWork") and not task["meetingId"]:
                if not event["eventId"].startswith("dec-scheduled:"):
                    raise ValueError("分红跟进的决定任务标识不符")
                task_id = event["eventId"].removeprefix("dec-scheduled:")
                context["scheduled"][task_id] = task


def checked_followup(report, task, book, context):
    scheme = report["schemeId"]
    work = task.get("decisionWork")
    placed = context["scheduled"].pop(report["taskId"], None)
    if not work:
        if placed is not None:
            raise ValueError("原本人决定的分红任务缺少执行主体")
        return {}
    person = work["person"]
    if placed != task:
        raise ValueError("股利债权跟进缺少同一本人决定排程")
    if scheme not in context["failures"]:
        raise ValueError("股利债权跟进缺少原定付款日拒付凭据")
    if report["kind"] == "DIVIDEND_SETTLE_V1":
        if person != context["chair"] or task["seatId"] != book["schemes"][scheme]["issuerOwnerId"]:
            raise ValueError("补付并非由发行人主席沿原账户办理")
        return {"followup":"RETRY_PAYMENT", "personPartyId":person, "originalFailureRef":context["failures"][scheme]}
    claim = book["claims"].get(task["claimId"])
    if (claim is None or claim["schemeId"] != scheme or task["evidenceRef"] != context["failures"][scheme]
            or context["holders"].get(claim["accountId"]) != (task["seatId"], person)):
        raise ValueError("减值的债权、个人账户持有人或原始拒付凭据不符")
    return {"followup":"HOLDER_IMPAIRMENT", "personPartyId":person, "originalFailureRef":task["evidenceRef"]}


def checked_dividend_amendment(frame, row, task, book, cash, issuer_symbol, context):
    """Keep the board proposal, implementation and any later registered rights separate."""
    scheme = row["schemeId"]
    terms = book["schemes"].get(scheme)
    now = row["atMillis"]
    if (not terms or terms["symbol"] != issuer_symbol or terms["companyAccountId"] not in cash
            or now >= terms["recordAtMillis"] or scheme in book["snapshots"]
            or any(c["schemeId"] == scheme for c in book["claims"].values())
            or any(p["schemeId"] == scheme for p in book["payments"])):
        raise ValueError("分红变更不属于当前发行人登记前的无权益方案")
    meeting = row["meetingId"]
    meeting_proposals = context.setdefault("amendmentProposals", {})
    roots = context.setdefault("amendmentVersions", {})
    root, version = roots.get(scheme, (scheme, 1))
    if row["reason"] == "AMENDMENT_PROPOSED":
        request = task["request"]
        amendment = request["amendment"]
        if (terms["phase"] != "AUTHORIZED" or amendment["currentSchemeId"] != scheme
                or any(terms[k] != request[k] for k in ("issuerOwnerId","companyAccountId","symbol"))
                or amendment["operation"] == "CANCEL" and any(terms[k] != request[k] for k in ("perShare","recordAtMillis","exAtMillis","payAtMillis"))
                or amendment["operation"] not in ("CANCEL", "REPLACE") or not amendment["reason"].strip()
                or type(amendment["expectedVersion"]) is not int or amendment["expectedVersion"] != version):
            raise ValueError("变更提案缺少获授权的原案、版本、理由或操作")
        meeting_proposals[meeting] = (request, terms.copy())
        return {**row, "stage":"AMENDMENT_PROPOSED", "operation":amendment["operation"],
                "expectedVersion":amendment["expectedVersion"], "amendmentReason":amendment["reason"]}
    proposal = meeting_proposals.get(meeting)
    if proposal is None:
        raise ValueError("分红变更实施缺少本次会议的原始提案")
    request, original = proposal
    amendment = request["amendment"]
    operation = amendment["operation"]
    receipts = [r for r in book["receipts"].values() if r["position"] == row["position"] and r["action"] == "AMEND"]
    if (len(receipts) != 1 or receipts[0]["atMillis"] != now
            or receipts[0]["eventId"] != "div-amend:" + meeting
            or book["receipts"].get(receipts[0]["eventId"]) != receipts[0]):
        raise ValueError("分红变更实施缺少唯一同帧分红账凭证")
    change = decode(receipts[0]["requestJson"])
    if (not change.get("authorizationRef") or amendment["currentSchemeId"] != scheme
            or any(change.get(k) != amendment[k] for k in ("currentSchemeId","expectedVersion","operation","reason"))
            or row["reason"] != {"CANCEL":"CANCELLED","REPLACE":"REPLACED"}[operation]
            or terms != {**original, "phase":"CANCELLED", "cancelReason":amendment["reason"]}):
        raise ValueError("分红更改凭证与原案、版本、原因或董事授权不同")
    replacement = change.get("replacement")
    publications = [decode(e["payload"]) for e in frame["events"] if e["type"] == "TASK_SCHEDULED_V1"]
    publications = [t for t in publications if t["kind"] == "INFORMATION_PUBLISH_VERSION_V1"]
    if len(publications) != 1 or publications[0]["dueTimeMillis"] != now + 1:
        raise ValueError("分红更改未在下一毫秒安排唯一的再次公告")
    scheduled = publications[0]
    notice = decode(scheduled["payload"])
    if (notice["docId"] != "dividend-public:" + root or notice["commandId"] != "div-publish:" + request["schemeId"]
            or notice["audienceKind"] != "PUBLIC" or not notice["body"].strip()
            or not any(e["eventId"] == "task-scheduled:" + scheduled["taskId"] for e in frame["events"])):
        raise ValueError("再次公告未沿原方案文号或缺少正式发布待办")
    out = {**row,"stage":row["reason"],"operation":operation,"expectedVersion":amendment["expectedVersion"],
           "amendmentReason":amendment["reason"],"authorizationRef":change["authorizationRef"],
           "noticeDocId":notice["docId"],"noticeVersion":version+1,"noticeScheduledAtMillis":scheduled["dueTimeMillis"]}
    context.setdefault("pendingAmendmentNotices", {})[scheduled["taskId"]] = (scheduled, out)
    if operation == "CANCEL":
        if replacement is not None:
            raise ValueError("已撤销方案含有替代付款条款")
        return out
    if not replacement or replacement["schemeId"] != request["schemeId"] or replacement["schemeId"] == scheme:
        raise ValueError("替代分红方案的标识与原议案不同")
    new = book["schemes"].get(replacement["schemeId"])
    fields = ("schemeId","symbol","issuerOwnerId","companyAccountId","perShare","recordAtMillis","exAtMillis","payAtMillis")
    if (not new or new["phase"] != "AUTHORIZED" or new["authorizationRef"] != change["authorizationRef"]
            or new["symbol"] != issuer_symbol or new["companyAccountId"] != terms["companyAccountId"]
            or new["issuerOwnerId"] != terms["issuerOwnerId"] or new["recordAtMillis"] <= now
            or any(request[k] != replacement[k] or new[k] != replacement[k] for k in fields)
            or replacement["schemeId"] in book["snapshots"]
            or any(c["schemeId"] == replacement["schemeId"] for c in book["claims"].values())
            or any(p["schemeId"] == replacement["schemeId"] for p in book["payments"])):
        raise ValueError("替代分红金额、日程或发行人未按议案获准")
    roots[new["schemeId"]] = (root, version+1)
    return {**out,"replacementSchemeId":new["schemeId"],"perShare":new["perShare"],
            "recordAtMillis":new["recordAtMillis"],"exAtMillis":new["exAtMillis"],"payAtMillis":new["payAtMillis"]}


def checked_amendment_notice(frame, now, context):
    """A pending board notice and its actual publication have different times and rows."""
    pending = context.get("pendingAmendmentNotices", {})
    if not pending:
        return None
    for event in frame["events"]:
        if event["type"] != "INFORMATION_REPORT_V1":
            continue
        report = decode(event["payload"])
        if report["taskId"] not in pending:
            continue
        scheduled, amendment = pending[report["taskId"]]
        completed = [e["payload"] for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"
                     and e["eventId"] == "task-completed:" + report["taskId"]]
        notice = decode(scheduled["payload"])
        if (not report["accepted"] or frame["result"] != report["reason"] or report["reason"] != "OK"
                or report["kind"] != scheduled["kind"] or report["subjectId"] != amendment["noticeDocId"]
                or report["commandId"] != notice["commandId"] or completed != [scheduled["payload"]]
                or frame["commandContent"] != scheduled["payload"] or report["position"] != frame["position"]
                or event["eventId"] != "information-report:" + report["taskId"]
                or not (now == report["timeMillis"] == scheduled["dueTimeMillis"])):
            raise ValueError("分红再次公告的真实时点、文号、任务或受理结果不符")
        del pending[report["taskId"]]
        return {"stage":"REANNOUNCED","issuer":amendment["issuer"],"accepted":True,"position":frame["position"],
                "atMillis":now,"schemeId":amendment["schemeId"],"meetingId":amendment["meetingId"],
                "noticeDocId":notice["docId"],"noticeVersion":amendment["noticeVersion"]}
    if any(scheduled["dueTimeMillis"] < now for scheduled, _ in pending.values()):
        raise ValueError("世界时钟已越过分红再次公告时点但缺少发布回执")
    return None


def checked_dividend(frame, now, book, previous_cash, cash, issuer_symbol, previous_claims=None, followup=None):
    rows = [e for e in frame["events"] if e["type"] == "DIVIDEND_REPORT_V1"]
    proofs = [e for e in frame["events"] if e["type"] == "DIVIDEND_CASH_PAYMENT_V1"]
    if not rows and not proofs:
        return None
    if len(rows) != 1:
        raise ValueError("分红实付或业务回执缺少唯一的分红任务")
    report = decode(rows[0]["payload"])
    stage = DIVIDEND_STAGES[report["kind"]]
    scheme = report["schemeId"]
    task_payloads = [e["payload"] for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"
                     and e["eventId"] == "task-completed:" + report["taskId"]]
    if (task_payloads != [frame["commandContent"]] or rows[0]["eventId"] != "dividend-report:" + report["taskId"]
            or (report["position"], report["atMillis"]) != (frame["position"], now)):
        raise ValueError("分红回执与已完成的任务、位置或时点不同")
    task = decode(task_payloads[0])
    amendment = (task.get("request") or {}).get("amendment") if stage == "PROPOSED" else None
    changed = report["reason"] in ("CANCELLED", "REPLACED")
    amend_proposal = report["reason"] == "AMENDMENT_PROPOSED"
    if (changed or amend_proposal or amendment) and (
            "issuer-dividend-amendments" not in OPENING_POLICIES.get(frame.get("runId"), {})
            or changed and (stage != "AUTHORIZED" or not report["accepted"])
            or amend_proposal and (stage != "PROPOSED" or not amendment or not report["accepted"])):
        raise ValueError("分红变更没有匹配该版本的提案或实施任务")
    if (task["commandId"] != report["commandId"] or task["meetingId"] != report["meetingId"]
            or (stage not in ("AUTHORIZED","IMPAIRMENT") and (amendment["currentSchemeId"] if amendment else task["schemeId"]) != scheme)):
        raise ValueError("分红决议、任务和方案标识不符")
    accepted = report["accepted"]
    expected_result = "ACCEPTED" if accepted else "REJECTED"
    if accepted and stage == "AUTHORIZED":
        expected_result = report["reason"] if changed else "AUTHORIZED"
    if (frame["result"] != expected_result
            or len(proofs) != int(accepted and stage == "SETTLED")):
        raise ValueError("分红结算标记与现金凭证数不符")
    row = {"issuer": "eng-a", "stage": stage, **report}
    if followup is not None and stage in ("SETTLED","IMPAIRMENT"):
        row.update(checked_followup(report,task,book,followup))
    if task.get("seatId") and stage in ("PROPOSED", "AUTHORIZED"):
        row["seatId"] = task["seatId"]
    if not proofs and cash != previous_cash:
        raise ValueError("未付款的分红任务发生现金变动")
    if not accepted:
        if amendment:
            stage = "AMENDMENT_PROPOSED"
        elif stage == "AUTHORIZED" and followup and task["meetingId"] in followup.get("amendmentProposals", {}):
            stage = "AMENDMENT_IMPLEMENTATION"
        row.update(stage="REJECTED", attemptedStage=stage)
        if (stage in ("REGISTERED", "EX_BOOKED", "SETTLED")
                and "issuer-dividend-amendments" in OPENING_POLICIES.get(frame.get("runId"), {})
                and book["schemes"].get(scheme, {}).get("phase") == "CANCELLED"):
            if scheme in book["snapshots"] or any(c["schemeId"] == scheme for c in book["claims"].values()):
                raise ValueError("登记前撤销的原方案仍有登记或债权")
            return {**row,"retiredBeforeRecord":True}
        if stage == "SETTLED" and scheme in book["schemes"]:
            row["holderFaceStillUnpaid"] = sum(c["face"]-c["paid"] for c in book["claims"].values() if c["schemeId"]==scheme)
            if (followup is not None and task.get("request") is not None and task["commandId"] == "div-pay:"+scheme
                    and now == book["schemes"][scheme]["payAtMillis"]):
                followup["failures"][scheme] = rows[0]["eventId"]
        return row
    if changed or amend_proposal:
        if followup is None:
            raise ValueError("分红变更缺少从开局连续恢复的议案上下文")
        return checked_dividend_amendment(frame, row, task, book, cash, issuer_symbol, followup)
    terms = book["schemes"][scheme]
    if (terms["symbol"] != issuer_symbol or terms["companyAccountId"] not in cash
            or stage != "IMPAIRMENT" and terms["phase"] != stage):
        raise ValueError("发行证券或确认后的分红方案阶段不同")
    row.update(symbol=issuer_symbol, perShare=terms["perShare"], payerAccount=terms["companyAccountId"])
    if stage == "AUTHORIZED":
        row["authorizationRef"] = terms["authorizationRef"]
        if not row["authorizationRef"]:
            raise ValueError("已授权分红缺少实际决议引用")
    if stage == "IMPAIRMENT":
        claim_id = task["claimId"]
        claim = book["claims"][claim_id]
        increases = [i for i in book["impairments"] if i["position"] == frame["position"]]
        expected = {"impairmentId":"div-impair:"+report["taskId"],"position":frame["position"],"claimId":claim_id,
                    "atMillis":now,"amount":task["amount"],"evidenceRef":task["evidenceRef"]}
        if (increases != [expected] or claim["schemeId"] != scheme or terms["phase"] != "EX_BOOKED"
                or task["amount"] <= 0 or previous_claims is None or claim_id not in previous_claims
                or {**previous_claims,claim_id:{**previous_claims[claim_id],
                    "impairment":previous_claims[claim_id]["impairment"]+task["amount"]}} != book["claims"]
                or claim["impairment"] > claim["face"]-claim["paid"]):
            raise ValueError("减值记录与任务、证据、增提金额或原债权不符")
        return {**row,"claimId":claim_id,"accountId":claim["accountId"],"evidenceRef":task["evidenceRef"],
                "claimImpairmentAdded":task["amount"],"holderNetReceivable":claim["face"]-claim["paid"]-claim["impairment"],
                "issuerFaceStillUnpaid":sum(c["face"]-c["paid"] for c in book["claims"].values() if c["schemeId"]==scheme)}
    if stage not in ("REGISTERED", "EX_BOOKED", "SETTLED"):
        return row
    rights = book["snapshots"][scheme]
    entries = {r["accountId"]: r for r in rights["entries"]}
    if (rights["schemeId"] != scheme or rights["recordAtMillis"] != terms["recordAtMillis"]
            or len(entries) != len(rights["entries"]) or sum(r["quantity"] for r in entries.values()) != rights["totalQuantity"]
            or sum(r["face"] for r in entries.values()) != rights["totalAmount"]
            or any(r["quantity"] <= 0 or r["face"] != r["quantity"] * terms["perShare"] for r in entries.values())):
        raise ValueError("登记股数、固定权利面额或登记时点不同")
    claims = {k:c for k,c in book["claims"].items() if c["schemeId"] == scheme}
    if stage == "REGISTERED":
        if now != rights["recordAtMillis"] or claims:
            raise ValueError("登记时点错误或登记已提前确认股利应收")
        return {**row, "registeredShares": rights["totalQuantity"], "registeredFace": rights["totalAmount"],
                "registeredAccounts": rights["entries"]}
    if (len(claims) != len(entries)
            or {c["accountId"]:(c["quantity"],c["face"]) for c in claims.values()}
            != {k:(r["quantity"],r["face"]) for k,r in entries.items()}):
        raise ValueError("逐户股利债权与登记权利不符")
    if stage == "EX_BOOKED":
        if now != terms["exAtMillis"] or any(c["paid"] for c in claims.values()):
            raise ValueError("除息时点错误或应收已被提前付现")
        return {**row, "receivablesBooked": rights["totalAmount"], "claims": list(claims.values())}
    cash_event, = proofs
    proof = decode(cash_event["payload"])
    payments = [p for p in book["payments"] if p["schemeId"] == scheme and p["position"] == frame["position"]]
    expected = {k:c["face"] for k,c in claims.items()}
    legs = proof["legs"]
    if (len(payments) != 1 or cash_event["eventId"] != "dividend-cash:" + scheme
            or payments[0]["cashEvidenceId"] != cash_event["eventId"]
            or payments[0]["atMillis"] != now or payments[0]["perClaim"] != expected
            or proof["schemeId"] != scheme or proof["companyAccountId"] != terms["companyAccountId"]
            or payments[0]["amount"] != rights["totalAmount"] or proof["total"] != payments[0]["amount"]
            or len(legs) != len(claims) or {s["claimId"]:s["amount"] for s in legs} != expected
            or any(s["accountId"] != claims[s["claimId"]]["accountId"] or s["accountId"] not in cash for s in legs)
            or any(c["paid"] != c["face"] for c in claims.values())):
        raise ValueError("分红实付凭证与债权、收款账户或结清记录不同")
    changes = Counter({terms["companyAccountId"]: -proof["total"]})
    for leg in legs:
        changes[leg["accountId"]] += leg["amount"]
    if set(cash) != set(previous_cash) or any(cash[k] - previous_cash[k] != changes[k] for k in cash):
        raise ValueError("分红实付与发行人及逐户现金腿不同")
    if followup is not None:
        released = {k:previous_claims[k]["impairment"] for k in claims}
        if (payments[0]["impairmentReleased"] != released or any(c["impairment"] != 0 for c in claims.values())
                or any(previous_claims[k]["face"] != c["face"] or previous_claims[k]["paid"] != 0 for k,c in claims.items())):
            raise ValueError("实付后逐户转回的减值与付款前债权不同")
        row["claimImpairmentReleased"] = sum(released.values())
    return {**row, "cashPaid": proof["total"], "recipients": legs}


MANUFACTURING_OPERATORS = {name: name + "-ops" for name in ("mfg-tech", "mfg-struct", "mfg-versa")}
RESERVED_OPS_CONTRACTS = {"OFFERED", "ACCEPTED", "SUBMITTED", "COMPLETED", "PAID"}


def record_batch_source(frame, now, operations, governance, accounts, before_cash, sources):
    if not operations or not frame["commandId"].startswith("task:"):
        return
    task = frame["commandId"][5:]
    report = operations["reports"].get(task)
    if not report or not report["accepted"] or report["companyPartyId"] not in MANUFACTURING_OPERATORS:
        return
    company, batch_id = report["companyPartyId"], report["businessId"]
    if report["action"] not in ("START_BATCH", "COMPLETE_BATCH"):
        return
    ledger = next(c["ledger"] for c in operations["companies"] if c["companyPartyId"] == company)
    batch = ledger["batches"][batch_id]
    owner = MANUFACTURING_OPERATORS[company]
    key = (owner, batch_id)
    if (report["position"] != frame["position"] or report["timeMillis"] != now or report["taskId"] != task
            or batch["batchId"] != batch_id):
        raise ValueError("制造批次与原生任务回报不同")
    if report["action"] == "COMPLETE_BATCH":
        if key not in sources or batch["status"] != "FINISHED" or batch["completesAt"] > now:
            raise ValueError("完工批次没有对应的真实投产回报")
        sources[key].update(finishedPosition=frame["position"], finishedAtMillis=now)
        return
    payer, payee = ledger["accounts"]["companyAccountId"], ledger["accounts"]["opsAccountId"]
    product, = [p for p in ledger["spec"]["products"] if p["productId"] == batch["productId"] and p["generation"] == batch["generation"]]
    amount = product["laborPerUnit"] * batch["quantity"]
    if (key in sources or batch["status"] != "IN_PROGRESS" or batch["startedAt"] != now or batch["quantity"] <= 0
            or batch["laborCost"] != amount or report["amount"] != amount or accounts[payee]["ownerId"] != owner
            or accounts[payer]["ownerId"] != ledger["accounts"]["companyOwnerId"]
            or before_cash[payer] - accounts[payer]["cash"] != amount or accounts[payee]["cash"] - before_cash[payee] != amount):
        raise ValueError("制造批次原人工与产品单耗、公司付款及运营户收款不同")
    if amount:
        commitment, = [x for x in governance["boards"][company]["board"]["commitments"]
                       if x["commitmentId"] == "ops-labor:" + batch_id]
        if (commitment["category"] != "PRODUCTION_LABOR" or commitment["reserved"] != amount
                or commitment["spent"] != amount or commitment["released"] != 0):
            raise ValueError("原生产人工与制造公司预算承诺不同")
    sources[key] = dict(manufacturer=company, manufacturerAccount=payer, operatorOwner=owner, operatorAccount=payee,
                        batchId=batch_id, productId=product["productId"], quantity=batch["quantity"], generation=batch["generation"],
                        productionLaborPerUnit=product["laborPerUnit"], originalFactoryLaborPayment=amount,
                        startPosition=frame["position"], finishedPosition=None, finishedAtMillis=None)


def check_grant(grants, grant_id, owner, who, when, first_seen):
    grant = grants.get(grant_id)
    if (not grant or grant["grantId"] != grant_id or grant["ownerId"] != owner or grant["personPartyId"] != who
            or not grant["startsAt"] <= when < grant["endsAt"]):
        raise ValueError("运营户具名代表、授权编号或期限与合同原件不同")
    # 同一世界毫秒可以有多笔确认。已核实的验收可先于该毫秒稍后确认的撤权。
    revoked = grant.get("revokedAt")
    if revoked is not None and (revoked < when or (revoked == when and first_seen)):
        raise ValueError("办理时运营授权已撤销")


def check_subcontracts(frame, contracts, grants, sources, accounts, now, prior_status):
    transitions = {None: {"OFFERED"}, "OFFERED": {"ACCEPTED", "EXPIRED", "DECLINED"},
                   "ACCEPTED": {"SUBMITTED", "EXPIRED"}, "SUBMITTED": {"COMPLETED", "PAID"}, "COMPLETED": {"PAID"}}
    stamped = {}
    for event in frame["events"]:
        if event["type"] == "NAMED_LABOR_CONTRACT_V1":
            c = decode(event["payload"])
            if c.get("opsMandateId") is not None:
                key = c["offerId"]
                if (key in stamped or contracts.get(key) != c or not frame["commandId"].startswith("task:")
                        or event["eventId"] != "named-labor:" + frame["commandId"][5:]):
                    raise ValueError("分包合同与同一任务的唯一原生回执不同")
                stamped[key] = c
    commitments, outstanding, open_scopes, new_offers = Counter(), Counter(), set(), set()
    statuses = {}
    for key, contract in contracts.items():
        issuing = contract.get("opsMandateId")
        if issuing is None:
            continue
        owner, status, wage = contract["companyPartyId"], contract["status"], contract["wage"]
        scope = (owner, contract.get("workId"))
        batch = sources.get(scope)
        before = prior_status.get(key)
        if ((before != status) != (key in stamped) or (before != status and status not in transitions.get(before, set()))):
            raise ValueError("分包合同进度缺少真实的本人任务回执或不遵守先后次序")
        statuses[key] = status
        if (not batch or batch["finishedAtMillis"] is None or batch["originalFactoryLaborPayment"] <= 0
                or not batch["finishedAtMillis"] <= contract["confirmedAtMillis"] <= now or key != contract["offerId"] or wage <= 0
                or contract["opportunityId"] != batch["productId"] or contract["docId"] != "ops-labor-batch:" + key
                or contract["version"] != 1 or contract["managerPartyId"] == contract["workerPartyId"]):
            raise ValueError("运营户分包不属于本户真实完工批次或本人专用摘录")
        check_grant(grants, issuing, owner, contract["managerPartyId"], contract["confirmedAtMillis"], before is None)
        if before is None:
            new_offers.add(batch["operatorAccount"])
        if status in RESERVED_OPS_CONTRACTS:
            if scope in open_scopes:
                raise ValueError("同一原制造批次有重复有效的具名工资合同")
            open_scopes.add(scope)
            commitments[issuing] += wage
            if status != "PAID":
                outstanding[batch["operatorAccount"]] += wage
        report = contract.get("report")
        if bool(report) != (status in {"SUBMITTED", "COMPLETED", "PAID"}) or (report and (
                report.get("reportId") != "labor-report:" + key or report.get("authorPartyId") != contract["workerPartyId"]
                or report.get("docId") != contract["docId"] or report.get("version") != contract["version"]
                or report.get("totalUnits") != batch["quantity"] or report.get("unitPrice") != batch["productionLaborPerUnit"]
                or not contract["confirmedAtMillis"] <= report["completedAtMillis"] <= now
                or report["completedAtMillis"] >= contract["deliverByMillis"])):
            raise ValueError("分包工人的署名报告、交付时点或原批次单位人工与数量不符")
        accepted = contract.get("opsAcceptance")
        if bool(accepted) != (status in {"COMPLETED", "PAID"}):
            raise ValueError("分包工资须有有效验收，提交报告本身不能确认工资")
        if accepted:
            at = accepted["atMillis"]
            if (accepted["offerId"] != key or accepted["personPartyId"] == contract["workerPartyId"]
                    or not report["completedAtMillis"] <= at <= now
                    or (status == "PAID" and not at <= contract["paidAtMillis"] <= now)):
                raise ValueError("运营户验收时间或签署人不符")
            check_grant(grants, accepted["grantId"], owner, accepted["personPartyId"], at, before not in {"COMPLETED", "PAID"})
        if key in stamped and status != "EXPIRED":
            command = decode(frame["commandContent"])
            args = decode(command["args"])
            tool = {"OFFERED": "labor.subcontract", "ACCEPTED": "labor.accept", "DECLINED": "labor.decline",
                    "SUBMITTED": "labor.perform", "COMPLETED": "labor.approve",
                    "PAID": "labor.opsPay" if before == "COMPLETED" else "labor.approve"}[status]
            if command["tool"] != tool or args["offerId"] != key:
                raise ValueError("分包回执与原办理工具或合同编号不同")
            if tool in {"labor.subcontract", "labor.approve", "labor.opsPay"}:
                check_grant(grants, args["grantId"], owner, command["person"], now, True)
                if (command["person"] == contract["workerPartyId"] or (tool == "labor.subcontract" and args["grantId"] != issuing)
                        or (tool == "labor.approve" and args["grantId"] != accepted["grantId"])):
                    raise ValueError("出约、验收及付款须由当时的本户代表办理")
            elif command["person"] != contract["workerPartyId"]:
                raise ValueError("签约、拒绝或交付须由工人本人办理")
    if prior_status.keys() - statuses.keys():
        raise ValueError("已确认的运营户合同从记录中消失")
    if any(amount > grants[grant]["budget"] for grant, amount in commitments.items()):
        raise ValueError("运营户已承诺的分包工资超过原授权累计额度")
    if any(outstanding[account] > accounts[account]["cash"] for account in new_offers):
        raise ValueError("新增分包超出运营户自有现金")
    return statuses


def checked_labor_payments(frame, now, engineering, access, accounts, previous_cash, seen,
                           manufacturing_sources=None, ops_status=None):
    """同一确认帧须有具名报告、已付合同、已用的既有预算及一进一出的实际现金。"""
    contracts = ((engineering or {}).get("labor") or {}).get("contracts", {})
    receipts = [event for event in frame["events"] if event["type"] == LABOR_PERSONAL_CAPITAL_FLOW]
    if not contracts and not receipts and not seen and not ops_status:
        return []
    paid = {key for key, contract in contracts.items() if contract["status"] == "PAID"}
    if not seen <= paid:
        raise ValueError("已实付的劳务合同在后续确认点消失")
    employers = {c["companyPartyId"]: c for c in engineering["config"]["companies"]}
    bindings = {(b["personPartyId"], b["accountId"]) for b in access["personAccounts"]}
    next_ops_status = None
    if ops_status or any(c.get("opsMandateId") is not None for c in contracts.values()):
        next_ops_status = check_subcontracts(frame, contracts, engineering["labor"].get("opsMandates", {}), manufacturing_sources or {},
                                             accounts, now, ops_status or {})
    for key, contract in contracts.items():
        if contract.get("opsMandateId") is not None or contract["status"] not in ("COMPLETED", "PAID"):
            continue
        report = contract.get("report") or {}
        company = employers[contract["companyPartyId"]]
        scope = next((c for c in company["contracts"] if c["contractId"] == contract["opportunityId"]), None)
        units = sum(scope["trancheUnits"]) if scope else None
        if contract.get("workId") is not None:
            work = engineering["companies"][contract["companyPartyId"]]["workOrders"].get(contract["workId"])
            if (not work or work["workId"] != contract["workId"] or work["status"] != "COMPLETED"
                    or work["contractId"] != contract["opportunityId"] or contract["docId"] != "labor-work-order:" + key):
                raise ValueError("具名工单核验必须关联同公司已完工单及本人专用摘录")
            units = work["units"]
        if (scope is None or key != contract["offerId"] or contract["wage"] <= 0
                or report.get("reportId") != "labor-report:" + key or report.get("authorPartyId") != contract["workerPartyId"]
                or report.get("docId") != contract["docId"] or report.get("version") != contract["version"]
                or report.get("unitPrice") != scope["unitPrice"] or report.get("totalUnits") != units
                or not contract["confirmedAtMillis"] <= report["completedAtMillis"] <= min(now, contract["deliverByMillis"])):
            raise ValueError("已确认劳务与署名报告、交付时间或原始工程机会不符")
        board = engineering["boards"][contract["companyPartyId"]]["board"]
        commitments = [c for c in board["commitments"] if c["commitmentId"] == "named-labor:" + key]
        is_paid = contract["status"] == "PAID"
        if len(commitments) != 1:
            raise ValueError("已确认劳务缺少唯一董事预算承诺")
        commitment = commitments[0]
        if (commitment["category"] != "PRODUCTION_LABOR" or commitment["reserved"] != contract["wage"]
                or commitment["released"] != 0 or commitment["spent"] != (contract["wage"] if is_paid else 0)
                or commitment["status"] != ("CLOSED" if is_paid else "ACTIVE")):
            raise ValueError("劳务费用、应付或实付与同一人工预算承诺不符")
    unpaid = frame.get("result") == "COMPLETED_UNPAID"
    submitted = frame.get("result") == "SUBMITTED" and any(e["type"] == "NAMED_LABOR_CONTRACT_V1" for e in frame["events"])
    if (unpaid or submitted) and (receipts or previous_cash != {k: v["cash"] for k,v in accounts.items()}):
        raise ValueError("交付待验收或已验收欠付的同一劳务帧发生现金转移")
    current, moves, rows = set(), Counter(), []
    for event in receipts:
        flow = decode(event["payload"])
        key = flow["flowId"].removeprefix("labor-capital:")
        contract = contracts.get(key)
        if (contract is None or key in seen or key in current or key not in paid
                or flow["flowId"] != event["eventId"] or flow["flowId"] != "labor-capital:" + key
                or flow["taskId"] is None or frame["commandId"] != "task:" + flow["taskId"]
                or flow["position"] != frame["position"] or flow["atMillis"] != now or contract["paidAtMillis"] != now):
            raise ValueError("劳务付款重复或缺少同一位置的已付合同")
        report = contract.get("report") or {}
        employer_account, personal_account = flow["fromAccountId"], flow["toAccountId"]
        if contract.get("opsMandateId") is not None:
            source = manufacturing_sources[(contract["companyPartyId"], contract["workId"])]
            paying_owner, paying_account = source["operatorOwner"], source["operatorAccount"]
        else:
            company = employers[contract["companyPartyId"]]
            if personal_account == company["opsAccountId"]:
                raise ValueError("工程劳务不得支付到原聚合人工账户")
            paying_owner, paying_account = company["companyOwnerId"], company["companyAccountId"]
        amount = flow["amount"]
        if (report["reportId"] != flow["evidenceRef"] or amount != contract["wage"]
                or flow["actorOwnerId"] != flow["fromOwnerId"] or flow["fromOwnerId"] != paying_owner
                or employer_account != paying_account or personal_account == paying_account
                or flow["toOwnerId"] != contract["workerOwnerId"] or personal_account != contract["workerAccountId"]
                or (contract["workerPartyId"], personal_account) not in bindings
                or accounts[personal_account]["ownerId"] != flow["toOwnerId"] or accounts[employer_account]["ownerId"] != flow["fromOwnerId"]):
            raise ValueError("劳务款和已交付报告、公司经营账户或本人财产权不符")
        current.add(key)
        moves[employer_account] -= amount
        moves[personal_account] += amount
        rows.append({"eventType": LABOR_PERSONAL_CAPITAL_FLOW, **flow})
    if current != paid - seen:
        raise ValueError("新确认已付的劳务合同缺少同帧个人资本流")
    if current and (previous_cash.keys() != accounts.keys() or any(
            accounts[key]["cash"] - previous_cash[key] != moves[key] for key in accounts)):
        raise ValueError("具名劳务实付与本帧现金逐户变动不符")
    seen.update(current)
    if next_ops_status is not None and ops_status is not None:
        ops_status.update(next_ops_status)
    return rows


def audit(source, target_days=None):
    if target_days is not None and target_days < 0:
        raise ValueError("目标实验日不能为负")
    file_digest = hashlib.sha256()
    prior_digest = hashlib.sha256(b"null").hexdigest()
    state, daily, pairs = {}, {}, Counter()
    prior_time, run_id, opening_total = 0, None, None
    opening, previous_cash, gaps = None, None, []
    decision_owners = {}
    read_ids, ops_worker_reads, registered_properties = {}, {}, {}
    job_reads, job_postings = {}, {}
    confirmed_trade_ids, filled_by_order = set(), Counter()
    orders, symbols = [], []
    dividends, issuer_symbol = None, None
    dividend_followup = None
    loan_profile, fields = None, FIELDS
    loan_requests = {}
    paid_labor = set()
    manufacturing_sources, ops_status = {}, {}
    dividend_meetings = set()
    for frame in checked_frames(source, file_digest):
        position = frame["position"]
        events = frame["events"]
        state_events = [e for e in events if e["type"] == "STATE_DELTA_V1"]
        if len(state_events) != 1:
            raise ValueError("需要 delta-v1 十公司日志，每个确认位置应有一份状态差量")
        delta = decode(state_events[0]["payload"])
        run_id = run_id or frame["runId"]
        if run_id not in OPENING_POLICIES or delta["version"] != "delta-v1":
            raise ValueError("此脚本仅复算标准十公司 v2 至 v25 紧凑日志")
        if (frame["runId"] != run_id or delta["runId"] != run_id or delta["position"] != position
                or delta["basePosition"] != position - 1 or delta["baseDigest"] != prior_digest):
            raise ValueError("运行、记录位置或相邻状态摘要不匹配")
        prior_digest = delta["resultDigest"]
        patch = delta["patch"]
        bank_receipts = []
        if loan_profile is not None:
            bank_receipts = [decode(e["payload"]) for e in events if e["type"] == "BANK_ACTION_V1"]
            bank_receipts = [r for r in bank_receipts if r["kind"] in ("LOAN_IMPAIR", "LOAN_WRITE_OFF", "LOAN_REPAY")]
            if bank_receipts:
                bank_before = decode(state["bank"]["stateJson"])
        previous_claims = None
        if dividends is not None and any(e["type"] == "DIVIDEND_REPORT_V1" for e in events):
            previous_claims = {key:claim.copy() for key,claim in dividends["claims"].items()}
        if position == 1:
            registries = [decode(e["payload"]) for e in events if e["type"] == "OPENING_REGISTRY_V1"]
            command = checked_opening(frame)
            if registries != [command["registry"]]:
                raise ValueError("首帧登记册与已确认开局命令不符")
            if patch["value"]["runId"] != run_id:
                raise ValueError("开局清单、状态与普通十公司运行身份不符")
            if "bank-loan-loss" in OPENING_POLICIES[run_id]:
                fields = (*FIELDS, "bank", "bankActions")
                loan_profile = decode(patch["value"]["bank"]["configJson"])["profile"]
            if run_id == "web-ten-company-autonomy-v25":
                fields = (*fields, "roles", "engineering", "companyOperations", "companyGovernance")
            state = {name: patch["value"].get(name) for name in fields}
            if "issuer-decisions" in OPENING_POLICIES[run_id]:
                dividends = patch["value"]["dividends"]
                issuer_symbol, = [s["symbol"] for s in registries[0]["securities"] if s["issuerOrganizationId"] == "eng-a"]
            if "dividend-claims" in OPENING_POLICIES[run_id]:
                dividend_followup = dividend_followup_context(patch["value"],registries[0])
        else:
            for name in fields:
                if name in patch["changes"]:
                    state[name] = patch_field(state[name], patch["changes"][name])
            if dividends is not None and "dividends" in patch["changes"]:
                dividends = patch_field(dividends, patch["changes"]["dividends"])
        now = state["timeMillis"]
        if now < prior_time:
            raise ValueError("世界时钟倒退")
        day = now // DAY
        if daily and day != prior_time // DAY:
            daily[prior_time // DAY]["closingBook"] = closing_book(orders, symbols)
        orders_changed = position == 1
        if position == 1:
            symbols = [security["symbol"] for security in registries[0]["securities"]]
            orders = patch["value"]["exchange"]["orders"]
        else:
            exchange = patch["changes"].get("exchange", {})
            if exchange.get("kind") == "replace":
                orders = exchange["value"]["orders"]
                orders_changed = True
            elif "orders" in exchange.get("changes", {}):
                orders = patch_field(orders, exchange["changes"]["orders"])
                orders_changed = True
        if day not in daily:
            if daily and day > prior_time // DAY + 1:
                gaps.append({"fromDay": prior_time // DAY + 1, "throughDay": day - 1})
            daily[day] = {"firstPosition": position, "firstTimeMillis": now, "trades": Counter(), "quantity": Counter(),
                          "turnover": Counter(), "orderOutcomes": Counter(), "readsByPerson": Counter(),
                          "decisionDispatches": 0, "dispatchesByPerson": Counter(), "decisionActionsScheduled": 0, "decisionAuditOutcomes": Counter(),
                          "capitalFlows": [], "confirmedEventTypes": Counter()}
        prior_time = now
        row = daily[day]
        row.update(lastPosition=position, lastTimeMillis=now)
        if position > 1 and ("roles" in patch["changes"] or any(e["type"] == PERSONAL_PROPERTY_REGISTERED for e in events)):
            current_properties = (state.get("roles") or {}).get("personalProperties", {})
            registered = personal_property_registrations(frame, now, registry, registered_properties, current_properties, state["accounts"])
            if registered:
                if previous_cash != {key: value["cash"] for key,value in state["accounts"].items()} or any(
                        e["type"] in (PERSONAL_ACCOUNT_OPENED, "CAPITAL_FLOW_V1", LABOR_PERSONAL_CAPITAL_FLOW) for e in events):
                    raise ValueError("自愿登记帧改变账户、现金或资本流")
                row.setdefault("personalPropertyRegistrations", []).extend(registered)
                personal_owners.update((r["ownerId"], r["personPartyId"]) for r in registered)
        if position > 1 and ("accounts" in patch["changes"] or any(e["type"] == PERSONAL_ACCOUNT_OPENED for e in events)):
            bindings = state.get("roles", {}).get("access", {}).get("personAccounts", [])
            for receipt in personal_account_openings(frame, now, registry, previous_cash.keys(), state["accounts"], bindings, registered_properties):
                row.setdefault("personalAccountOpenings", []).append(receipt)
                if dividend_followup is not None:
                    dividend_followup["holders"][receipt["accountId"]] = (receipt["ownerId"], receipt["personPartyId"])
        capital_legs = Counter()
        if position > 1 and "companyOperations" in state and "companyOperations" in patch["changes"]:
            record_batch_source(frame, now, state["companyOperations"], state["companyGovernance"], state["accounts"],
                                previous_cash, manufacturing_sources)
        if "engineering" in state and (position == 1 or "engineering" in patch["changes"]
                or any(e["type"] == LABOR_PERSONAL_CAPITAL_FLOW for e in events)):
            row["capitalFlows"].extend(checked_labor_payments(frame, now, state["engineering"], state["roles"]["access"],
                    state["accounts"], previous_cash, paid_labor, manufacturing_sources, ops_status))
        trades, order_reports = [], []
        for event in events:
            kind = event["type"]
            row["confirmedEventTypes"][kind] += 1
            if kind == TRADE:
                t = decode(event["payload"])
                trades.append(t)
                symbol, qty, price = t["symbol"], t["quantity"], t["price"]
                if t["timeMillis"] != now or qty <= 0 or price <= 0:
                    raise ValueError("成交时点、数量或价格不合法")
                if t["tradeId"] in confirmed_trade_ids:
                    raise ValueError("成交编号在确认记录中重复")
                confirmed_trade_ids.add(t["tradeId"])
                filled_by_order[t["buyOrderId"]] += qty
                filled_by_order[t["sellOrderId"]] += qty
                row["trades"][symbol] += 1
                row["quantity"][symbol] += qty
                row["turnover"][symbol] += price * qty
                pairs[t["buyAccountId"], t["sellAccountId"]] += 1
            elif kind == ORDER:
                report = decode(event["payload"])
                if report["timeMillis"] != now or report["position"] != position:
                    raise ValueError("订单回报时点或位置与确认帧不符")
                order_reports.append(report)
                row["orderOutcomes"][f"{report['kind']}/{report['accepted']}/{report['reason']}"] += 1
            elif kind in ("LABOR_POSTING_V1", "LABOR_APPLICATION_V1"):
                item = decode(event["payload"])
                posting_id = item["postingId"]
                actual = state["engineering"]["labor"]["recruitment"][posting_id]
                if {"accounts", "securities", "social"} & patch["changes"].keys():
                    raise ValueError("招聘或报名帧含资金、股份或通用社交变更")
                if kind == "LABOR_POSTING_V1":
                    if posting_id in job_postings or item != actual or item["publishedAtMillis"] != now or item["applicants"]:
                        raise ValueError("职位发布与同帧具名劳务账不符")
                    job_postings[posting_id] = {**item, "applicants": {}}
                    row.setdefault("laborPostings", []).append(posting_id)
                else:
                    person = item["personPartyId"]
                    posting = job_postings[posting_id]
                    read_at = job_reads.get((person, posting_id))
                    if (person in posting["applicants"] or read_at is None or item["appliedAtMillis"] != now
                            or not posting["publishedAtMillis"] <= read_at <= now < posting["applyByMillis"]):
                        raise ValueError("报名缺少已读且仍在期限内的对应职位")
                    posting["applicants"][person] = now
                    if posting != actual:
                        raise ValueError("该职位的报名记录与劳务账不符")
                    row.setdefault("laborApplications", []).append(item)
            elif kind == "NAMED_LABOR_CONTRACT_V1":
                contract = decode(event["payload"])
                if contract.get("opsMandateId") is not None:
                    if (contract["workerOwnerId"], contract["workerPartyId"]) not in personal_owners:
                        raise ValueError("分包工人与开局实名财产主体不同")
                    if contract["status"] == "SUBMITTED":
                        ref = (contract["workerPartyId"], contract["docId"], contract["version"])
                        completed = ops_worker_reads.get(ref)
                        if completed is None or not contract["confirmedAtMillis"] <= completed <= contract["report"]["completedAtMillis"]:
                            raise ValueError("工人提交的具名报告缺少此前本人完成指定版本的实际阅读")
            elif kind == READ:
                observed = decode(event["payload"])
                if observed["docId"].startswith("labor-posting:") and observed["version"] == 1:
                    job_reads[(observed["personPartyId"], observed["docId"][len("labor-posting:"):])] = observed["completedAt"]
                if observed["docId"].startswith("ops-labor-batch:"):
                    ref = (observed["personPartyId"], observed["docId"], observed["version"])
                    ops_worker_reads.setdefault(ref, observed["completedAt"])
                if checked_reread(frame, event["payload"], observed, now, read_ids):
                    row["completedRereads"] = row.get("completedRereads", 0) + 1
                row["readsByPerson"][observed["personPartyId"]] += 1
            elif kind == "DECISION_OPENED_V1":
                for decision in decode(event["payload"]):
                    decision_owners[decision["actionId"]] = decision["personPartyId"]
            elif kind == "DECISION_AUDIT_V1":
                audit_row = decode(event["payload"])
                if audit_row["runId"] != run_id or audit_row["position"] != position or audit_row["outcome"] != frame["result"]:
                    raise ValueError("决定审计与确认帧不一致")
                row["decisionAuditOutcomes"][f"{audit_row['kind']}/{audit_row['outcome']}"] += 1
            elif kind == "DECISION_ACTION_SCHEDULED_V1":
                row["decisionActionsScheduled"] += 1
            elif kind in {"CAPITAL_FLOW_V1", "RESOURCE_PRIMARY_CAPITAL_V1"}:
                flow = decode(event["payload"])
                if flow["atMillis"] != now or flow["position"] != position or flow["amount"] <= 0:
                    raise ValueError("实缴资本流的时点、位置或金额不合法")
                capital_legs[flow["fromAccountId"]] -= flow["amount"]
                capital_legs[flow["toAccountId"]] += flow["amount"]
                row["capitalFlows"].append({"eventType": kind, **flow})
            elif kind == "DECISION_DISPATCH_V1":
                dispatch = decode(event["payload"])
                row["dispatchesByPerson"][decision_owners[dispatch["actionId"]]] += 1
                row["decisionDispatches"] += 1
        if trades or order_reports:
            check_trade_orders(trades, order_reports, orders)
        if orders_changed or trades:
            ledger_fills = {o["orderId"]: o["filled"] for o in orders if o["filled"]}
            if ledger_fills != filled_by_order:
                raise ValueError("按买卖原单累计的成交数量与订单账不符")
        cash = {key: account["cash"] for key, account in state["accounts"].items()}
        if dividends is not None:
            entries = row.setdefault("issuerDividendReceipts", [])
            board_receipt = dividend_board_receipt(frame, now, dividend_meetings)
            if board_receipt is not None:
                entries.append(board_receipt)
            if dividend_followup is not None:
                track_dividend_decisions(events,dividend_followup)
                notice = checked_amendment_notice(frame,now,dividend_followup)
                if notice is not None:
                    entries.append(notice)
            receipt = checked_dividend(frame, now, dividends, previous_cash, cash, issuer_symbol, previous_claims, dividend_followup)
            if position > 1 and "dividends" in patch["changes"] and (receipt is None or not receipt["accepted"]):
                raise ValueError("分红账有变但缺少同帧已接受任务")
            totals = row.setdefault("issuerDividendTotals", dict.fromkeys(("registeredFace","receivablesBooked","cashPaid"),0))
            if dividend_followup is not None:
                totals.setdefault("claimImpairmentAdded",0)
                totals.setdefault("claimImpairmentReleased",0)
            if receipt is not None:
                entries.append(receipt)
                for metric in totals:
                    totals[metric] += receipt.get(metric,0)
        if loan_profile is not None:
            loan_rows = row.setdefault("bankLoanReceipts", [])
            loan_flows = row.setdefault("bankLoanFlows", dict.fromkeys(("loanImpairmentAdded", "loanPrincipalWrittenOff",
                    "repaidPrincipal", "writtenOffPrincipalRecovered", "loanProvisionReleased"), 0))
            for result in bank_receipts:
                if result["atMillis"] != now:
                    raise ValueError("贷款回执与世界时点不符")
                entry, amounts = checked_loan_receipt(frame, result, bank_before, decode(state["bank"]["stateJson"]),
                        loan_profile, (state["bankActions"] or {}).get("loans", {}), previous_cash == cash, loan_requests)
                loan_rows.append(entry)
                for k, amount in amounts.items():
                    loan_flows[k] += amount
        for account, net in capital_legs.items():
            if cash[account] - previous_cash[account] != net:
                raise ValueError("资本实缴事件与同一帧的账户资金增减不符")
        total = sum(cash.values(), Decimal(0))
        if opening_total is None:
            opening_total = total
            registry = registries[0]
            personal_owners = {(o["ownerId"], o["partyId"]) for o in registry["owners"] if o["kind"] == "PERSON"}
            opening = {"position": position, "timeMillis": now, "stateDigest": prior_digest,
                       "cashByAccount": cash, **opening_people(registry, state["accounts"], patch["value"]["securities"]["lots"])}
        if position == row["firstPosition"]:
            row["cashBeforeFirstFrame"] = previous_cash
        previous_cash = cash
        row["cashTotal"] = total
        row["cashByAccount"] = cash
        row["cashChangeFromOpening"] = total - opening_total
    if not daily:
        raise ValueError("没有已确认的开局")
    daily[prior_time // DAY]["closingBook"] = closing_book(orders, symbols)
    result = {"runId": run_id, "journalSHA256": file_digest.hexdigest(), "lastPosition": position,
            "lastTimeMillis": prior_time, "lastStateDigest": prior_digest, "openingCash": opening_total, "opening": opening,
            "daysWithoutConfirmedFramesBetweenObservedDays": gaps,
            "targetTimeMillis": None if target_days is None else target_days * DAY,
            "targetTimeReached": None if target_days is None else prior_time >= target_days * DAY,
            "naturalSampleValidity": "NOT_ASSESSED",
            "orderedCounterparties": [{"buy": b, "sell": s, "fills": n} for (b,s),n in sorted(pairs.items())],
            "daysWithConfirmedFrames": daily}
    labor_book = (state.get("engineering") or {}).get("labor") or {}
    if job_postings != labor_book.get("recruitment", {}):
        raise ValueError("期末职位及报名清单与逐帧记录不符")
    if job_postings:
        result["laborRecruitment"] = job_postings
    labor = labor_book.get("contracts", {})
    if labor:
        result["namedLaborContracts"] = [labor[k] for k in sorted(labor)]
    operators = {c["companyPartyId"] for c in labor.values() if c.get("opsMandateId") is not None}
    if operators:
        result["manufacturingLaborPayments"] = [receipt for (owner, _), receipt in sorted(manufacturing_sources.items())
                                               if owner in operators]
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--target-days", type=int, help="校准填 90，正式评价填 180；只检查时间覆盖")
    args = parser.parse_args()
    result = audit(args.journal, args.target_days)
    with args.output.open("x", encoding="utf8") as target:
        json.dump(result, target, indent=2, ensure_ascii=False, default=str)
        target.write("\n")
