"""对照两档居民市场已封存的同一世界时段。零成交股票保留空 OHLC。"""
import argparse
from collections import Counter, defaultdict
from decimal import Decimal
import hashlib
import json
from pathlib import Path
from typing import NamedTuple

from audit_ten_company_market import MINUTE, phase, resolution_times
from audit_ten_company_run import DAY, ORDER, TRADE, check_trade_orders, checked_frames, decode, patch_field


class Market(NamedTuple):
    symbols: list
    trades: list
    clock: int
    digest: str
    halts: dict
    closed_at: int | None
    cash: list
    households: int
    opening_version: str
    attention_policy: str | None = None


def opening_versions(frame, identity, households):
    records = [e["payload"] for e in frame["events"] if e["type"] == "RUN_MANIFEST_V1"]
    if frame.get("commandId") != "__open__" or records != [frame.get("commandContent")]:
        raise ValueError("首帧必须包含与开局命令一致的唯一运行清单")
    manifest = decode(records[0])["manifest"]
    policies = manifest["dataVersions"]
    supported = {f"ten-company-households-{households}-v1": None,
                 f"ten-company-households-{households}-v2": "personal-quote-watch-v1"}
    attention = policies.get("resident-market-attention")
    if (households not in (30, 100) or identity not in supported or attention != supported[identity]
            or ("resident-market-attention" in policies and attention is None)):
        raise ValueError("居民世界编号或行情关注策略与开局不符")
    if (manifest["runId"] != identity or policies.get("resident-households") != str(households)
            or policies.get("branch-profile-run", identity) != identity):
        raise ValueError("家庭户数或策略来源与开局身份不符")
    version = policies.get("resident-opening")
    if not isinstance(version,str) or not version.strip():
        raise ValueError("开局清单缺少 resident-opening 版本")
    return version, attention


def read_market(path, households):
    identity = None
    attention = None
    digest = hashlib.sha256()
    symbols, trades, trade_ids = [], [], set()
    clock = None
    exchange = None
    issuers, halts = {}, {}
    closed_at, cash, accounts, version = None, [], {}, None
    for frame in checked_frames(path, digest):
        if frame["position"] == 1:
            identity = frame["runId"]
            version, attention = opening_versions(frame, identity, households)
        elif frame["runId"] != identity:
            raise ValueError(f"{path} 中的运行身份发生了变化")
        elif any(e["type"] == "RUN_MANIFEST_V1" for e in frame["events"]):
            raise ValueError("只允许首帧声明开局版本")
        fills, reports = [], []
        prior = clock
        command = frame["commandId"]
        prior_accounts = {k: dict(v) for k,v in accounts.items()} if command.startswith("task:resident-life:") else {}
        for event in frame["events"]:
            kind = event["type"]
            if kind == "OPENING_REGISTRY_V1":
                securities = decode(event["payload"])["securities"]
                if symbols or frame["position"] != 1 or len(securities) != 10:
                    raise ValueError("十公司证券登记必须唯一且来自开局")
                issuers = {s["symbol"]: s["issuerOrganizationId"] for s in securities}
                symbols = list(issuers)
            elif kind == "STATE_DELTA_V1":
                patch = decode(event["payload"])["patch"]
                if patch["kind"] == "replace":
                    state = patch["value"]
                    clock, exchange, accounts = state["timeMillis"], state["exchange"], state["accounts"]
                    if frame["position"] == 1 and state.get("bank") and issuers:
                        halts.update(resolution_times(state["bank"], issuers))
                else:
                    changes = patch.get("changes", {})
                    if "timeMillis" in changes:
                        clock = patch_field(clock, changes["timeMillis"])
                    if "exchange" in changes:
                        exchange = patch_field(exchange, changes["exchange"])
                    if "accounts" in changes:
                        accounts = patch_field(accounts, changes["accounts"])
            elif kind == TRADE:
                trade = decode(event["payload"])
                if trade["tradeId"] in trade_ids or trade["symbol"] not in symbols:
                    raise ValueError("重复成交或未知证券")
                trade_ids.add(trade["tradeId"])
                fills.append(trade)
            elif kind == ORDER:
                reports.append(decode(event["payload"]))
        if clock is None or exchange is None:
            raise ValueError("缺少已确认的交易所状态或时钟")
        if prior is not None and clock < prior:
            raise ValueError("确认帧时钟倒退")
        for event in frame["events"]:
            if event["type"] == "ISSUER_RESOLUTION_HALT_V1":
                halt = decode(event["payload"])
                if issuers.get(halt["symbol"]) != halt["issuer"]:
                    raise ValueError("停牌发行人与证券不符")
                halts.setdefault(halt["symbol"], clock)
        if exchange["closed"] and closed_at is None:
            closed_at = clock
        check_trade_orders(fills, reports, exchange["orders"])
        for f in fills:
            if (f["timeMillis"] != clock or f["price"] <= 0 or type(f["quantity"]) is not int
                    or f["quantity"] <= 0 or f["buyAccountId"] == f["sellAccountId"]):
                raise ValueError("成交时间、股数或价格与确认帧不符")
        trades.extend(fills)
        if command.startswith("task:resident-life:"):
            task = command.removeprefix("task:")
            completed = [decode(e["payload"]) for e in frame["events"] if e["type"] == "TASK_COMPLETED_V1"]
            if len(completed) != 1:
                raise ValueError("居民现金任务缺少唯一的原始到期回执")
            bill = completed[0]
            moved = [decode(e["payload"]) for e in frame["events"] if e["type"] == "CASH_TRANSFERRED_V1"]
            paid = frame["result"] == "TRANSFERRED"
            if moved != ([bill] if paid else []):
                raise ValueError("居民现金回执与实际转账不一致")
            from_id, to_id, amount = bill["fromId"], bill["toId"], bill["amount"]
            if (amount <= 0 or from_id == to_id or from_id not in prior_accounts or to_id not in prior_accounts
                    or bill["actorOwnerId"] != prior_accounts[from_id]["ownerId"]):
                raise ValueError("付款金额或付款主体与原账不符")
            legs = [decode(e["payload"]) for e in frame["events"] if e["type"] == "CAPITAL_FLOW_V1"]
            expected = dict(prior_accounts)
            if paid:
                if len(legs) != 1:
                    raise ValueError("已付家庭账单缺少唯一资本流事实")
                leg = legs[0]
                evidence = (task, bill["commandId"], frame["position"], clock, bill["actorOwnerId"], from_id, to_id,
                            prior_accounts[from_id]["ownerId"], prior_accounts[to_id]["ownerId"], amount, bill["capital"]["evidenceRef"])
                if tuple(leg[k] for k in ("taskId", "commandId", "position", "atMillis", "actorOwnerId", "fromAccountId",
                        "toAccountId", "fromOwnerId", "toOwnerId", "amount", "evidenceRef")) != evidence:
                    raise ValueError("家庭支付的凭据、收付款方或金额与资本流不符")
                expected[from_id] = dict(expected[from_id], cash=expected[from_id]["cash"]-amount)
                expected[to_id] = dict(expected[to_id], cash=expected[to_id]["cash"]+amount)
            elif legs:
                raise ValueError("未付家庭账单产生了资本流")
            if expected != accounts:
                raise ValueError("家庭账单与收付款双方的实际现金变动不符")
            category = task.split(":")[2]
            if ":service:arrears-emergency:" in task:
                category = "emergencyArrears"
            elif ":service:arrears-living:" in task:
                category = "livingArrears"
            cash.append((clock, category, bill["amount"], paid))
    if clock is None or len(set(symbols)) != 10:
        raise ValueError("缺少十公司开局或已确认的世界时钟")
    return Market(symbols, trades, clock, digest.hexdigest(), halts, closed_at, cash, households, version, attention)


def minute_coverage(day, symbol, fills, end, halt, closed_at):
    stops = [end, (day + 1) * DAY]
    stops.extend(t for t in (halt, closed_at) if t is not None)
    eligible = [m for m in range(day * 1440 + 570, min(day * 1440 + 900, min(stops) // MINUTE))
                if phase(m * MINUTE, False) == "OPEN" and not (symbol == "HY1" and 630 <= m < 660)]
    traded = {f["timeMillis"] // MINUTE for f in fills}
    gaps = []
    for minute in eligible:
        if minute in traded:
            continue
        if gaps and gaps[-1][1] == minute * MINUTE:
            gaps[-1][1] += MINUTE
        else:
            gaps.append([minute * MINUTE, (minute + 1) * MINUTE])
    return len(eligible), len(traded.intersection(eligible)), gaps


def adjacent_close_moves(fills, end, halt, closed_at):
    """只比较相邻、已走完且都有成交的自然分钟，每分钟取最后一笔。"""
    cutoff = min(t for t in (end, halt, closed_at) if t is not None) // MINUTE
    closes = {f["timeMillis"] // MINUTE: f["price"] for f in fills if f["timeMillis"] // MINUTE < cutoff}
    counts = {"up": 0, "down": 0, "flat": 0}
    for minute, price in closes.items():
        previous = closes.get(minute - 1)
        if previous is not None:
            counts["up" if price > previous else "down" if price < previous else "flat"] += 1
    return counts


def compare(markets, start_day, opening_half_hour=False):
    if [m.households for m in markets] != [30, 100]:
        raise ValueError("对照需要一份30户与一份100户原始开局")
    if markets[0].opening_version != markets[1].opening_version:
        raise ValueError(f"居民经济方案版本不一致：{markets[0].opening_version} / {markets[1].opening_version}")
    if markets[0].attention_policy != markets[1].attention_policy:
        raise ValueError("居民行情关注策略版本不一致")
    if set(markets[0].symbols) != set(markets[1].symbols):
        raise ValueError("两档证券清单不一致")
    end = min(m.clock for m in markets)
    if start_day < 0 or start_day * DAY > end:
        raise ValueError("对照起日须在两档已运行的共同区间内")
    start = start_day * DAY
    limit = None
    if opening_half_hour:
        start += 570 * MINUTE
        limit = start + 30 * MINUTE
        if end < start or start_day % 7 >= 5:
            raise ValueError("所选交易日的开盘时点须在两档共同观测区间内")
        end = min(end, limit)
    results = []
    for market in markets:
        symbols, trades, clock = market.symbols, market.trades, market.clock
        cells = defaultdict(list)
        for trade in trades:
            if start <= trade["timeMillis"] <= end and (limit is None or trade["timeMillis"] < limit):
                cells[trade["timeMillis"] // DAY, trade["symbol"]].append(trade)
        rows = []
        for day in range(start_day, end // DAY + 1):
            if day % 7 >= 5:
                continue
            for symbol in symbols:
                fills = cells[day, symbol]
                prices = [f["price"] for f in fills]
                sellers = Counter()
                for f in fills:
                    sellers[f["sellAccountId"]] += f["quantity"]
                volume = sum(sellers.values())
                eligible, complete_traded, empty_ranges = minute_coverage(day, symbol, fills, end, market.halts.get(symbol), market.closed_at)
                buyers = sorted({f["buyAccountId"] for f in fills})
                rows.append({
                    "day": day, "symbol": symbol, "completeRegularSession": end >= day * DAY + 54_000_000,
                    "open": prices[0] if prices else None, "high": max(prices, default=None),
                    "distinctPrices": sorted(set(prices)),
                    "adjacentMinuteCloseMoves": adjacent_close_moves(fills, end, market.halts.get(symbol), market.closed_at),
                    "low": min(prices, default=None), "close": prices[-1] if prices else None,
                    "fills": len(fills), "volume": volume,
                    "turnoverYuan": sum((f["price"] * f["quantity"] for f in fills), Decimal("0.00")),
                    "tradedMinutes": len({f["timeMillis"] // 60_000 for f in fills}),
                    "completeTradableMinutes": eligible, "completeMinutesWithTrades": complete_traded,
                    "emptyCompleteMinuteRangesMillis": empty_ranges,
                    "buyerAccounts": buyers, "buyerAccountCount": len(buyers), "sellerAccountCount": len(sellers),
                    "sellerVolumes": dict(sorted(sellers.items())),
                    "largestSellerVolumeShare": Decimal(max(sellers.values())) / volume if volume else None,
                    "ninaSellVolume": sellers["HOUSE-NINA"],
                })
        cash_totals = {k: {"attempts": 0, "paid": 0, "paidYuan": Decimal("0.00"), "rejected": 0}
                       for k in ("wage", "living", "emergency", "service", "livingArrears", "emergencyArrears")}
        for at, category, amount, paid in market.cash:
            if start <= at <= end and (limit is None or at < limit):
                row = cash_totals[category]
                row["attempts"] += 1
                row["paid" if paid else "rejected"] += 1
                if paid:
                    row["paidYuan"] += amount
        results.append({"confirmedThroughMillis": clock, "journalSHA256": market.digest, "days": rows,
                        "householdCashReceipts": cash_totals})
    return {"startDay": start_day, "commonThroughMillis": end, "residentOpeningVersion": markets[0].opening_version,
            "residentMarketAttention": markets[0].attention_policy,
            "minuteRanges": "[startMillis,endMillisExclusive)",
            "households30": results[0], "households100": results[1]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal30", type=Path)
    parser.add_argument("journal100", type=Path)
    parser.add_argument("--start-day", type=int, default=0, help="第零日为周一")
    parser.add_argument("--opening-half-hour", action="store_true", help="比较所选日 09:30 至 10:00（不含 10:00）的共同样本")
    args = parser.parse_args()
    samples = [read_market(args.journal30, 30), read_market(args.journal100, 100)]
    print(json.dumps(compare(samples, args.start_day, args.opening_half_hour), ensure_ascii=False, indent=2, default=str))
