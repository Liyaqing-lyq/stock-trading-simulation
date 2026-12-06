"""同一窗口的价量、账户归属、交易分钟与比较截止回归。"""
import hashlib
import json
import struct
import tempfile
import unittest
from decimal import Decimal
from pathlib import Path

from compare_household_markets import MINUTE, adjacent_close_moves, compare, minute_coverage, read_market


class HouseholdComparisonTest(unittest.TestCase):
    def test_opening_window_excludes_ten_and_gaps_break_the_price_line(self):
        fills = [{"timeMillis": minute * MINUTE, "price": Decimal(price)}
                 for minute, price in [(570, "9.00"), (571, "9.25"), (572, "9.25"),
                                       (574, "9.00"), (575, "8.99")]]
        self.assertEqual({"up": 1, "flat": 1, "down": 0},
                         adjacent_close_moves(fills, 575 * MINUTE + 50, None, None))
        with tempfile.TemporaryDirectory() as tmp:
            markets = []
            for count in (30, 100):
                path = Path(tmp) / str(count)
                self.fixture(path, count, 610 * MINUTE)
                market = read_market(path, count)
                at_ten = dict(market.trades[-1], timeMillis=600 * MINUTE, price=Decimal("10.22"))
                markets.append(market._replace(trades=[*market.trades, at_ten]))
            window = compare(markets, 0, opening_half_hour=True)
            row = next(r for r in window["households30"]["days"] if r["symbol"] == "A")
            self.assertEqual(600 * MINUTE, window["commonThroughMillis"])
            self.assertEqual(30, row["completeTradableMinutes"])
            self.assertEqual(4, row["fills"])
            self.assertNotIn(Decimal("10.22"), row["distinctPrices"])

    def fixture(self, path, households, cutoff, corruption=None, emergency=False, version="equal-size-ten-issuers-v1",
                generation="v1", attention=None):
        symbols = ["HY1", "A", *[f"S{i}" for i in range(8)]]
        run_id = f"ten-company-households-{households}-{generation}"
        manifest = {"manifest": {"runId": run_id, "dataVersions": {"resident-households": str(households),
                     "branch-profile-run": run_id, "resident-opening": version}}}
        if attention is not None:
            manifest["manifest"]["dataVersions"]["resident-market-attention"] = attention
        accounts = {"HOUSEHOLD-028": {"ownerId":"household-028","cash":2000},
                    "RESIDENT-SERVICES": {"ownerId":"resident-services","cash":5000}}
        def event(kind, body):
            return {"type": kind, "payload": json.dumps(body)}
        def state(body):
            body.setdefault("accounts", accounts)
            return event("STATE_DELTA_V1", {"patch": {"kind": "replace", "value": body}})
        registry = {"securities": [{"symbol": s, "issuerOrganizationId": "issuer-"+s} for s in symbols]}
        opening = {"timeMillis": 0, "exchange": {"closed": False, "orders": []}}
        frames = [[event("RUN_MANIFEST_V1", manifest),event("OPENING_REGISTRY_V1", registry), state(opening)]]
        orders = []
        first = 570 * MINUTE
        # 来单买价高于先挂的卖价，成交按卖价。三个成交分别在相同毫秒、下一分钟、共同截止之后。
        for i, (at, px, qty, seller) in enumerate([
                (first, 9.50, 100, "HOUSE-NINA"),
                (first, 9.80, 200, "HOUSE-OTHER"),
                (first+MINUTE, 9.60, 100, "HOUSE-OTHER"),
                (first+4*MINUTE, 10.00, 100, "HOUSE-OTHER")]):
            if at > cutoff:
                break
            buyer = "H-BUY" if i < 2 else "H-OTHER-BUY"
            bid, ask = 2*i+2, 2*i+1
            orders.extend([{"orderId": ask, "sequence": ask, "accountId": seller, "side": "SELL",
                            "type": "LIMIT", "symbol": "A", "limitPrice": px},
                           {"orderId": bid, "sequence": bid, "accountId": buyer, "side": "BUY",
                            "type": "LIMIT", "symbol": "A", "limitPrice": 10.50}])
            fill = {"tradeId": i+1, "timeMillis": at, "price": px, "quantity": qty, "symbol": "A",
                    "buyAccountId": buyer, "sellAccountId": seller, "buyOrderId": bid, "sellOrderId": ask}
            report = {"orderId": bid, "tradeIds": [i+1], "accepted": True}
            if i == 0:
                if corruption == "price": fill["price"] = 10.50
                if corruption == "account": fill["sellAccountId"] = "OTHER"
                if corruption == "receipt": report["tradeIds"] = []
            frames.append([event("EXCHANGE_TRADE_V1", fill),event("EXCHANGE_ORDER_REPORT_V1", report),
                           state({"timeMillis": at, "exchange": {"closed": False, "orders": orders}})])
        last = {"timeMillis": cutoff, "exchange": {"closed": False, "orders": orders}}
        frames.append([])
        if emergency:
            task = "resident-life:28:emergency:0"
            bill = {"commandId":task, "actorOwnerId":"household-028", "capital":{"evidenceRef":"pipe-repair"},
                    "fromId": "HOUSEHOLD-028", "toId": "RESIDENT-SERVICES", "amount": 1290.00}
            frames[-1].extend([event("TASK_COMPLETED_V1", bill), event("CASH_TRANSFERRED_V1", bill)])
            leg = {"taskId":task, "commandId":task, "position":len(frames), "atMillis":cutoff, "actorOwnerId":"household-028",
                   "fromAccountId":"HOUSEHOLD-028", "toAccountId":"RESIDENT-SERVICES", "fromOwnerId":"household-028",
                   "toOwnerId":"resident-services", "amount":1290 if corruption!="flow-amount" else 1291, "evidenceRef":"pipe-repair"}
            frames[-1].append(event("CAPITAL_FLOW_V1",leg))
            last["accounts"] = {"HOUSEHOLD-028":dict(accounts["HOUSEHOLD-028"],cash=710),
                                "RESIDENT-SERVICES":dict(accounts["RESIDENT-SERVICES"],cash=6290 if corruption!="cash-leg" else 6289)}
        if emergency:
            changes = {account: {"kind":"object","removed":[],"changes":{"cash":{"kind":"replace","value":values["cash"]}}}
                       for account,values in last["accounts"].items()}
            frames[-1].append(event("STATE_DELTA_V1",{"patch":{"kind":"object","removed":[],"changes":{
                "timeMillis":{"kind":"replace","value":cutoff}, "accounts":{"kind":"object","removed":[],"changes":changes}}}}))
        else:
            frames[-1].append(state(last))
        with path.open("wb") as stream:
            for n, events in enumerate(frames, 1):
                is_bill = emergency and n == len(frames)
                command = "__open__" if n==1 else "task:resident-life:28:emergency:0" if is_bill else f"c{n}"
                content = json.dumps(manifest) if n==1 else ""
                if n==1 and corruption in ("GOD_TAKEOVER","ORDINARY_FORK"):
                    command, content = "__branch__", json.dumps({"branch":{"kind":corruption}})
                if n==1 and corruption=="manifest-override":
                    content = json.dumps({"manifest":{"runId":run_id,"dataVersions":{}}})
                raw = json.dumps({"position": n, "commandId": command,
                                  "commandContent": content, "result": "TRANSFERRED" if is_bill else "", "runId": run_id,
                                  "events": events}).encode()
                stream.write(struct.pack(">ii", len(raw), ~len(raw)) + raw + hashlib.sha256(raw).digest())

    def test_common_window_accounts_passive_prices_and_empty_minutes(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)/"small"
            q = Path(tmp)/"large"
            self.fixture(p, 30, 575*MINUTE)
            self.fixture(q, 100, 573*MINUTE+1200)
            comparison = compare([read_market(p, 30),read_market(q, 100)],0)
            self.assertEqual(comparison["households30"]["days"], comparison["households100"]["days"])
            rows = {r["symbol"]: r for r in comparison["households30"]["days"]}
            a = rows["A"]
            self.assertEqual([Decimal("9.50"), Decimal("9.60"), Decimal("9.80")], a["distinctPrices"])
            self.assertEqual({"up": 0, "down": 1, "flat": 0}, a["adjacentMinuteCloseMoves"])
            self.assertEqual((Decimal("9.50"),Decimal("9.80"),Decimal("9.50"),Decimal("9.60")),
                             (a["open"],a["high"],a["low"],a["close"]))
            self.assertEqual((3,400,Decimal("3870.00"),2,2,100,Decimal(".75")),
                             (a["fills"],a["volume"],a["turnoverYuan"],a["buyerAccountCount"],a["sellerAccountCount"],
                              a["ninaSellVolume"],a["largestSellerVolumeShare"]))
            self.assertEqual([[572*MINUTE,573*MINUTE]],a["emptyCompleteMinuteRangesMillis"])
            self.assertEqual((None,0,0,3),(rows["HY1"]["close"],rows["HY1"]["volume"],
                                           rows["HY1"]["completeMinutesWithTrades"],rows["HY1"]["completeTradableMinutes"]))
            self.assertFalse(a["completeRegularSession"])

    def test_partial_halts_and_lunch_have_no_empty_bars(self):
        minutes,sampled,gaps = minute_coverage(0,"HY1",[],781*MINUTE+2000,None,None)
        self.assertEqual((91,0),(minutes,sampled))
        self.assertEqual([(570,630),(660,690),(780,781)],[(a//MINUTE,b//MINUTE) for a,b in gaps])
        self.assertEqual((1,0,[[570*MINUTE,571*MINUTE]]),
                         minute_coverage(0,"A",[],690*MINUTE,571*MINUTE+100,None))

    def test_real_cash_leg_counts_separately_from_trading_volume(self):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)/"with-repair"
            self.fixture(path,30,573*MINUTE,emergency=True)
            sample=read_market(path,30)
            other=Path(folder)/"large"
            self.fixture(other,100,573*MINUTE)
            cash=compare([sample,read_market(other,100)],0)["households30"]["householdCashReceipts"]
            self.assertEqual({"attempts":1,"paid":1,"paidYuan":Decimal("1290.00"),"rejected":0},cash["emergency"])
            self.assertEqual(0,cash["living"]["paid"])

    def test_same_versions_can_compare_but_a_legacy_and_current_pair_cannot(self):
        with tempfile.TemporaryDirectory() as folder:
            a,b = Path(folder)/"a", Path(folder)/"b"
            v1, v2 = "equal-size-ten-issuers-v1", "household-liquidity-and-living-costs-v2"
            current = "household-liquidity-and-living-costs-v3"
            for first,second in [(v1,v1),(v2,v2),(current,current),(v1,v2),(v2,v1),(v2,current),(current,v1)]:
                with self.subTest(first=first,second=second):
                    self.fixture(a,30,573*MINUTE,version=first)
                    self.fixture(b,100,573*MINUTE,version=second)
                    pair = [read_market(a,30),read_market(b,100)]
                    if first==second:
                        self.assertEqual(first, compare(pair,0)["residentOpeningVersion"])
                    else:
                        with self.assertRaisesRegex(ValueError,"版本不一致"): compare(pair,0)

    def test_attention_policy_is_bound_to_the_native_run_generation(self):
        attention = "personal-quote-watch-v1"
        with tempfile.TemporaryDirectory() as folder:
            a, b = Path(folder)/"a", Path(folder)/"b"
            for first, second in (("v1","v1"), ("v2","v2"), ("v1","v2"), ("v2","v1")):
                with self.subTest(first=first, second=second):
                    self.fixture(a,30,573*MINUTE,generation=first,attention=attention if first=="v2" else None)
                    self.fixture(b,100,573*MINUTE,generation=second,attention=attention if second=="v2" else None)
                    pair = [read_market(a,30),read_market(b,100)]
                    if first == second:
                        self.assertEqual(attention if first=="v2" else None, compare(pair,0)["residentMarketAttention"])
                    else:
                        with self.assertRaisesRegex(ValueError,"关注策略"): compare(pair,0)
            for generation, policy in (("v1",attention),("v2",None),("v2","unknown"),("v3",attention)):
                with self.subTest(generation=generation,policy=policy):
                    self.fixture(a,30,573*MINUTE,generation=generation,attention=policy)
                    with self.assertRaises(ValueError): read_market(a,30)

    def test_cash_receipts_must_match_capital_flow_and_double_entry(self):
        with tempfile.TemporaryDirectory() as folder:
            p=Path(folder)/"cash"
            for broken in ("flow-amount","cash-leg"):
                with self.subTest(broken=broken):
                    self.fixture(p,30,573*MINUTE,broken,True)
                    with self.assertRaises(ValueError): read_market(p,30)

    def test_only_original_opening_commands_with_their_own_manifest_are_accepted(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder)/"branch"
            for broken in ("GOD_TAKEOVER","ORDINARY_FORK","manifest-override"):
                with self.subTest(broken=broken):
                    self.fixture(p,30,573*MINUTE,broken)
                    with self.assertRaises(ValueError): read_market(p,30)
            self.fixture(p,30,573*MINUTE,version="")
            with self.assertRaisesRegex(ValueError,"resident-opening"): read_market(p,30)

    def test_corrupt_order_parties_maker_price_or_receipt_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)/"invalid"
            for corruption in ("account","price","receipt"):
                with self.subTest(corruption=corruption):
                    self.fixture(p,30,572*MINUTE,corruption)
                    with self.assertRaises(ValueError): read_market(p,30)


if __name__ == "__main__":
    unittest.main()
