import copy
import json
import unittest
from decimal import Decimal as D

from audit_ten_company_run import LABOR_PERSONAL_CAPITAL_FLOW, checked_labor_payments
from report_labor_performance import add_labor


class NamedLaborAuditTest(unittest.TestCase):
    def setUp(self):
        self.contract = dict(offerId="offer", status="PAID", wage=D("20.00"), companyPartyId="eng-a", workerOwnerId="alice",
                workerPartyId="alice", workerAccountId="PERSON-SEC-alice", docId="opportunity:A1", opportunityId="A1", version=1, paidAtMillis=120,
                confirmedAtMillis=89,deliverByMillis=149,report=dict(reportId="labor-report:offer",authorPartyId="alice",docId="opportunity:A1",
                version=1,completedAtMillis=108,unitPrice=D("80.00"),totalUnits=8))
        self.engineering=dict(config=dict(companies=[dict(companyPartyId="eng-a",companyOwnerId="eng-a",companyAccountId="ENG-A",opsAccountId="ENG-A-OPS",
                contracts=[dict(contractId="A1",unitPrice=D("80.00"),trancheUnits=[5,3])])]),
                labor=dict(contracts={"offer":self.contract}),
                boards={"eng-a":dict(board=dict(commitments=[dict(commitmentId="named-labor:offer",category="PRODUCTION_LABOR",
                        reserved=D("20.00"),spent=D("20.00"),released=D("0.00"),status="CLOSED")]))})
        self.flow=dict(flowId="labor-capital:offer",taskId="pay-task",commandId="pay-cmd",position=8,atMillis=120,
                actorOwnerId="eng-a",fromOwnerId="eng-a",fromAccountId="ENG-A",toOwnerId="alice",toAccountId="PERSON-SEC-alice",
                evidenceRef="labor-report:offer",amount=20)
        self.frame=dict(position=8,commandId="task:pay-task",events=[dict(type=LABOR_PERSONAL_CAPITAL_FLOW,
                eventId="labor-capital:offer",payload=json.dumps(self.flow))])
        self.access=dict(personAccounts=[dict(personPartyId="alice",accountId="PERSON-SEC-alice")])
        self.cash_before={"ENG-A":D("5000.00"),"PERSON-SEC-alice":D("0.00"),"ENG-A-OPS":D("20.00")}
        self.accounts={"ENG-A":dict(ownerId="eng-a",cash=D("4980.00")),"PERSON-SEC-alice":dict(ownerId="alice",cash=D("20.00")),
                "ENG-A-OPS":dict(ownerId="external",cash=D("20.00"))}

    def verify(self, seen):
        return checked_labor_payments(self.frame,120,self.engineering,self.access,self.accounts,self.cash_before,seen)

    def test_signed_report_budget_cash_and_owner_are_required_for_each_unique_payment(self):
        seen=set()
        receipts=self.verify(seen)
        self.assertEqual(len(receipts),1)
        self.assertEqual(seen,{"offer"})
        with self.assertRaises(ValueError): self.verify(seen)
        for field,value in (("fromAccountId","ENG-A-OPS"),("toAccountId","ENG-A"),("evidenceRef","unrelated"),("amount",21)):
            with self.subTest(field=field):
                self.frame["events"][0]["payload"]=json.dumps({**self.flow,field:value})
                with self.assertRaises(ValueError): self.verify(set())
        self.frame["events"][0]["payload"]=json.dumps(self.flow)
        self.accounts["ENG-A-OPS"]["cash"]=D("40.00")
        with self.assertRaises(ValueError): self.verify(set())
        self.accounts["ENG-A-OPS"]["cash"]=D("20.00")
        self.engineering["boards"]["eng-a"]["board"]["commitments"][0]["spent"]=D("0.00")
        with self.assertRaises(ValueError): self.verify(set())
        self.frame["events"].clear()
        with self.assertRaises(ValueError): self.verify(set())

    def test_paid_unpaid_and_absent_contracts_keep_personal_returns_and_old_report_fields(self):
        receipts=self.verify(set())
        standalone=copy.deepcopy(self.contract)
        standalone.update(status="COMPLETED",paidAtMillis=None,offerId="later")
        standalone["report"]["reportId"]="labor-report:later"
        report=dict(runId="world",endPosition=8,journalSha256="cut",accounts=[dict(accountId=k,ownerId=v["ownerId"]) for k,v in self.accounts.items()],
                    owners=[dict(ownerId="alice",kind="PERSON",openingValuation=dict(netWorth="0.00"),
                                 cutoffValuation=dict(netWorth="20.00"),performance=dict(timeWeightedReturn="0.00"))])
        evidence=dict(runId="world",lastPosition=8,journalSHA256="cut",daysWithConfirmedFrames={0:dict(capitalFlows=receipts)})
        self.assertEqual(add_labor(copy.deepcopy(report),evidence),report)
        evidence["namedLaborContracts"]=[self.contract,standalone]
        result=add_labor(copy.deepcopy(report),evidence)
        owner = result["owners"][0]
        self.assertEqual(owner["performance"],report["owners"][0]["performance"])
        self.assertEqual(owner["cutoffValuation"],dict(netWorth="40.00",investmentNetWorth="20.00",laborReceivable="20.00"))
        self.assertEqual(owner["netWorthChange"],"40.00")
        self.assertEqual(result["namedLabor"]["companies"]["eng-a"],dict(expense="40.00",payable="20.00"))
        self.assertEqual(result["namedLabor"]["people"]["alice"],dict(earned="40.00",receivable="20.00",paidCash="20.00"))
        self.assertIn("operatingLaborPayments",result["accounts"][0])
        self.assertNotIn("laborIncomeCapitalFlows",result["accounts"][0])
        self.assertEqual(result["accounts"][1]["laborIncomeCapitalFlows"][0]["flowId"],"labor-capital:offer")
        self.assertEqual(add_labor(copy.deepcopy(result),evidence),result)
        incomplete=copy.deepcopy(report)
        incomplete["owners"][0]["cutoffValuation"]["netWorth"]=None
        unknown=add_labor(incomplete,evidence)["owners"][0]
        self.assertIsNone(unknown["cutoffValuation"]["netWorth"])
        self.assertIsNone(unknown["netWorthChange"])
        self.assertEqual(unknown["cutoffValuation"]["laborReceivable"],"20.00")
        evidence["journalSHA256"]="wrong"
        with self.assertRaises(ValueError): add_labor(report,evidence)

    def test_unpaid_delivery_keeps_cash_and_the_original_budget_until_settlement(self):
        self.frame.update(result="COMPLETED_UNPAID",events=[])
        self.contract.update(status="COMPLETED",paidAtMillis=None)
        budget=self.engineering["boards"]["eng-a"]["board"]["commitments"][0]
        budget.update(spent=0,status="ACTIVE")
        for account,cash in self.cash_before.items(): self.accounts[account]["cash"]=cash
        self.assertEqual(self.verify(set()),[])
        self.contract["report"]["totalUnits"]=9
        with self.assertRaises(ValueError): self.verify(set())
        self.contract["report"]["totalUnits"]=8
        budget["released"]=20
        with self.assertRaises(ValueError): self.verify(set())
        budget["released"]=0
        self.accounts["PERSON-SEC-alice"]["cash"]+=1
        with self.assertRaises(ValueError): self.verify(set())

    def test_finished_work_order_uses_its_own_delivered_units_and_private_extract(self):
        self.contract.update(workId="work-a",docId="labor-work-order:offer")
        self.contract["report"].update(docId="labor-work-order:offer",totalUnits=3)
        work=dict(workId="work-a",contractId="A1",units=3,status="COMPLETED")
        self.engineering["companies"]={"eng-a":dict(workOrders={"work-a":work})}
        self.assertEqual(len(self.verify(set())),1)
        self.contract["report"]["totalUnits"]=8
        with self.assertRaises(ValueError): self.verify(set())
        self.contract["report"]["totalUnits"]=3
        work["status"]="IN_PROGRESS"
        with self.assertRaises(ValueError): self.verify(set())

if __name__ == "__main__":
    unittest.main()
