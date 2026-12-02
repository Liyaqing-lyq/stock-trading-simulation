"""为 report_owner_performance.py 的同一截止报告补入具名劳务的费用、应付与逐户资本来源。"""
import argparse
import json
from decimal import Decimal
from pathlib import Path

from audit_ten_company_run import LABOR_PERSONAL_CAPITAL_FLOW, audit


def add_labor(report, evidence):
    if (report["runId"] != evidence["runId"] or report["endPosition"] != evidence["lastPosition"]
            or report["journalSha256"] != evidence["journalSHA256"]):
        raise ValueError("绩效报告和劳务回执必须来自同一封卷及截止位置")
    contracts = evidence.get("namedLaborContracts", [])
    if not contracts:
        return report
    companies, people, operators = {}, {}, {}
    for contract in contracts:
        operator = None
        if contract.get("opsMandateId") is not None:
            operator = operators.setdefault(contract["companyPartyId"], {
                "contractsAwaitingReview": 0, "acceptedExpense": Decimal("0.00"),
                "payable": Decimal("0.00"), "paidCash": Decimal("0.00")})
            if contract["status"] == "SUBMITTED":
                operator["contractsAwaitingReview"] += 1
        if contract["status"] not in ("COMPLETED", "PAID"):
            continue
        delivery = contract.get("report") or {}
        if (not delivery.get("reportId") or delivery.get("authorPartyId") != contract["workerPartyId"]
                or delivery.get("docId") != contract["docId"] or delivery.get("version") != contract["version"]):
            raise ValueError("已确认劳务费用缺少签名报告或相符的原始资料版本")
        worker = people.setdefault(contract["workerOwnerId"], {"earned": Decimal("0.00"), "receivable": Decimal("0.00"), "paidCash": Decimal("0.00")})
        wage = contract["wage"]
        if operator is None:
            company = companies.setdefault(contract["companyPartyId"], {"expense": Decimal("0.00"), "payable": Decimal("0.00")})
            company["expense"] += wage
        else:
            if not contract.get("opsAcceptance"):
                raise ValueError("运营户分包费用缺少已确认验收")
            company = operator
            operator["acceptedExpense"] += wage
            if contract["status"] == "PAID":
                operator["paidCash"] += wage
        worker["earned"] += wage
        if contract["status"] == "COMPLETED":
            company["payable"] += wage
            worker["receivable"] += wage
        else:
            worker["paidCash"] += wage
    accounts = {a["accountId"]: a for a in report["accounts"]}
    for row in accounts.values():
        row.pop("laborIncomeCapitalFlows", None)
        row.pop("operatingLaborPayments", None)
    credited = {}
    for day in evidence["daysWithConfirmedFrames"].values():
        for flow in day["capitalFlows"]:
            if flow["eventType"] != LABOR_PERSONAL_CAPITAL_FLOW:
                continue
            worker = accounts[flow["toAccountId"]]
            employer = accounts[flow["fromAccountId"]]
            if worker["ownerId"] != flow["toOwnerId"] or employer["ownerId"] != flow["fromOwnerId"]:
                raise ValueError("工资付款与绩效报告账户权属不符")
            receipt = {**flow, "amount": str(flow["amount"])}
            worker.setdefault("laborIncomeCapitalFlows", []).append(receipt)
            employer.setdefault("operatingLaborPayments", []).append(receipt)
            credited[flow["toOwnerId"]] = credited.get(flow["toOwnerId"], Decimal("0.00")) + flow["amount"]
    owners = {row["ownerId"]: row for row in report["owners"]}
    for owner, values in people.items():
        if credited.get(owner, Decimal("0.00")) != values["paidCash"]:
            raise ValueError("本人工资实付与个人资本流不符")
        row = owners[owner]
        if row["kind"] != "PERSON":
            raise ValueError("领取具名劳务报酬的财产主体必须为本人")
        opening, cutoff = row["openingValuation"], row["cutoffValuation"]
        investment = cutoff.get("investmentNetWorth", cutoff["netWorth"])
        cutoff["investmentNetWorth"] = investment
        cutoff["laborReceivable"] = str(values["receivable"])
        total = Decimal(investment) + values["receivable"] if investment is not None else None
        cutoff["netWorth"] = str(total) if total is not None else None
        start = opening["netWorth"] if opening is not None else row["registrationNetWorth"]
        row["netWorthChange"] = str(total - Decimal(start)) if total is not None and start is not None else None
    for totals in (companies, people):
        for key, figures in totals.items():
            totals[key] = {field: str(amount) for field, amount in figures.items()}
    report["namedLabor"] = {"companies": companies, "people": people,
                            "basis": "已确认未付工资计入本人净资产。实付后由工资应收转为现金。"
                                     "investmentNetWorth 和 performance 按投资权益计算，实际到账的劳动报酬列资本流。"}
    if operators:
        sources = evidence["manufacturingLaborPayments"]
        for owner, values in operators.items():
            batches = [b for b in sources if b["operatorOwner"] == owner]
            if not batches:
                raise ValueError("运营户分包费用缺少制造公司原批次人工")
            values["manufacturer"] = batches[0]["manufacturer"]
            values["operatorAccount"] = batches[0]["operatorAccount"]
            values["factoryBatchLaborReceived"] = sum((b["originalFactoryLaborPayment"] for b in batches), Decimal("0.00"))
            for key, value in list(values.items()):
                if isinstance(value, Decimal):
                    values[key] = str(value)
        report["namedLabor"]["manufacturingOperators"] = operators
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal", type=Path, help="同一普通十公司原生封卷")
    parser.add_argument("owner_report", type=Path, help="report_owner_performance.py 已完成的 JSON")
    parser.add_argument("output", type=Path, help="新建带劳务账的逐户绩效报告")
    args = parser.parse_args()
    report = json.loads(args.owner_report.read_bytes())
    add_labor(report, audit(args.journal))
    with args.output.open("x", encoding="utf8") as out:
        json.dump(report, out, ensure_ascii=False, indent=2, default=str)
        out.write("\n")
