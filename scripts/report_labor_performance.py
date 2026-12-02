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
    companies, people = {}, {}
    for contract in contracts:
        if contract["status"] not in ("COMPLETED", "PAID"):
            continue
        delivery = contract.get("report") or {}
        if (not delivery.get("reportId") or delivery.get("authorPartyId") != contract["workerPartyId"]
                or delivery.get("docId") != contract["docId"] or delivery.get("version") != contract["version"]):
            raise ValueError("已确认劳务费用缺少签名报告或相符的原始资料版本")
        company = companies.setdefault(contract["companyPartyId"], {"expense": Decimal("0.00"), "payable": Decimal("0.00")})
        worker = people.setdefault(contract["workerOwnerId"], {"earned": Decimal("0.00"), "receivable": Decimal("0.00"), "paidCash": Decimal("0.00")})
        wage = contract["wage"]
        company["expense"] += wage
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
    for owner, values in people.items():
        if credited.get(owner, Decimal("0.00")) != values["paidCash"]:
            raise ValueError("本人工资实付与个人资本流不符")
    report["namedLabor"] = {"companies": companies, "people": people,
                            "basis": "资料核验报告交付后确认费用和劳动报酬。实际付入本人账户时单列投资资本来源，未付款保留应付。"}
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
