import json
import unittest
from decimal import Decimal as D

from audit_ten_company_run import LABOR_PERSONAL_CAPITAL_FLOW, checked_labor_payments, record_batch_source
from report_labor_performance import add_labor


class ManufacturingSubcontractAuditTest(unittest.TestCase):
    def setUp(self):
        self.payer, self.operator, self.worker = "MFG-TECH-CASH", "MFG-TECH-OPS", "PERSON-SEC-alice"
        self.amount = D("8.00")
        self.before = {self.payer: 100, self.operator: 0, self.worker: 0}
        self.accounts = {self.payer: dict(ownerId="mfg-tech", cash=92),
                         self.operator: dict(ownerId="mfg-tech-ops", cash=8), self.worker: dict(ownerId="alice", cash=0)}
        self.batch = dict(batchId="batch", status="IN_PROGRESS", productId="P", generation=1,
                          startedAt=10, completesAt=20, quantity=2, laborCost=self.amount)
        self.report = dict(companyPartyId="mfg-tech", accepted=True, businessId="batch", action="START_BATCH",
                           position=2, timeMillis=10, taskId="batch-task", amount=self.amount)
        ledger = dict(spec=dict(products=[dict(productId="P", generation=1, laborPerUnit=D("4.00"))]),
                      accounts=dict(companyOwnerId="mfg-tech", companyAccountId=self.payer, opsAccountId=self.operator),
                      batches={"batch": self.batch})
        self.operations = dict(companies=[dict(companyPartyId="mfg-tech", ledger=ledger)], reports={"batch-task": self.report})
        self.budget = dict(commitmentId="ops-labor:batch", category="PRODUCTION_LABOR", reserved=8, spent=8, released=0)
        self.board = dict(boards={"mfg-tech": dict(board=dict(commitments=[self.budget]))})
        self.sources, self.status, self.paid = {}, {}, set()
        self.worker_access = dict(personAccounts=[dict(personPartyId="alice", accountId=self.worker)])
        self.subcontract = dict(offerId="job", companyPartyId="mfg-tech-ops", managerPartyId="bob", workerPartyId="alice",
                workerOwnerId="alice", workerAccountId=None, wage=3, docId="ops-labor-batch:job", version=1,
                opportunityId="P", workId="batch", opsMandateId="first", confirmedAtMillis=30, deliverByMillis=100,
                report=None, opsAcceptance=None, paidAtMillis=None)
        grants = {g: dict(grantId=g, ownerId="mfg-tech-ops", personPartyId=p, budget=3, startsAt=start,
                          endsAt=end, revokedAt=revoked) for g,p,start,end,revoked in
                  [("first","bob",25,90,50), ("next","carol",50,200,None)]}
        self.books = dict(config=dict(companies=[]), labor=dict(contracts={"job": self.subcontract}, opsMandates=grants))

    def record_batch(self):
        frame = dict(position=self.report["position"], commandId="task:batch-task")
        record_batch_source(frame, self.report["timeMillis"], self.operations, self.board, self.accounts, self.before, self.sources)

    def finish_batch(self):
        self.record_batch()
        self.report.update(action="COMPLETE_BATCH", position=4, timeMillis=20)
        self.batch["status"] = "FINISHED"
        self.record_batch()
        self.before = {account: row["cash"] for account,row in self.accounts.items()}

    def frame(self, status, time, person, tool, grant=None, events=()):
        c = self.subcontract
        c["status"] = status
        if status == "SUBMITTED":
            c["report"] = dict(reportId="labor-report:" + c["offerId"], authorPartyId="alice", docId=c["docId"],
                               version=1, completedAtMillis=time, totalUnits=2, unitPrice=4)
        if status == "COMPLETED":
            c["opsAcceptance"] = dict(offerId="job", grantId=grant, personPartyId=person, atMillis=time)
        if status == "PAID":
            c.update(paidAtMillis=time, workerAccountId=self.worker)
        args = {"offerId":c["offerId"], "grantId":grant}
        command = dict(person=person, tool=tool, args=json.dumps(args))
        return dict(position=time, result="COMPLETED_UNPAID" if status == "COMPLETED" else status,
                    commandId="task:work", commandContent=json.dumps(command),
                    events=[dict(eventId="named-labor:work", type="NAMED_LABOR_CONTRACT_V1", payload=json.dumps(c)), *events])

    def check(self, frame):
        return checked_labor_payments(frame, frame["position"], self.books, self.worker_access, self.accounts,
                                      self.before, self.paid, self.sources, self.status)

    def prepare_offer(self):
        self.finish_batch()
        self.check(self.frame("OFFERED", 30, "bob", "labor.subcontract", "first"))

    def prepare_submission(self):
        self.prepare_offer()
        self.check(self.frame("ACCEPTED", 40, "alice", "labor.accept"))
        self.check(self.frame("SUBMITTED", 60, "alice", "labor.perform"))

    def owner_report(self, receipts=()):
        report = dict(runId="run", endPosition=1, journalSha256="cut",
                      owners=[dict(ownerId="alice", kind="PERSON", openingValuation=dict(netWorth="0.00"),
                                   cutoffValuation=dict(netWorth=f"{self.accounts[self.worker]['cash']:.2f}"),
                                   performance=dict(timeWeightedReturn="0.00"))],
                      accounts=[dict(accountId=k, ownerId=v["ownerId"]) for k,v in self.accounts.items()])
        evidence = dict(runId="run", lastPosition=1, journalSHA256="cut", namedLaborContracts=[self.subcontract],
                        manufacturingLaborPayments=list(self.sources.values()), daysWithConfirmedFrames={"0":dict(capitalFlows=receipts)})
        return add_labor(report, evidence)

    def test_original_batch_requires_actual_two_leg_payment_and_manufacturer_budget(self):
        self.accounts[self.operator]["cash"] = 7
        with self.assertRaises(ValueError): self.record_batch()
        self.accounts[self.operator]["cash"] = 8
        self.budget["spent"] = 7
        with self.assertRaises(ValueError): self.record_batch()
        self.budget["spent"] = 8
        self.batch["laborCost"] = 9
        with self.assertRaises(ValueError): self.record_batch()
        self.batch["laborCost"] = 8
        self.finish_batch()
        source, = self.sources.values()
        self.assertEqual((source["originalFactoryLaborPayment"], source["quantity"], source["startPosition"],
                          source["finishedPosition"], source["finishedAtMillis"]), (8, 2, 2, 4, 20))

    def test_operator_cannot_exceed_its_own_funding_or_use_unfinished_batches(self):
        self.record_batch()
        with self.assertRaises(ValueError): self.check(self.frame("OFFERED", 30, "bob", "labor.subcontract", "first"))
        self.sources.clear()
        self.finish_batch()
        self.subcontract["wage"] = 4
        with self.assertRaises(ValueError): self.check(self.frame("OFFERED", 30, "bob", "labor.subcontract", "first"))
        self.books["labor"]["opsMandates"]["first"]["budget"] = 100
        self.subcontract["wage"] = 9
        with self.assertRaises(ValueError): self.check(self.frame("OFFERED", 30, "bob", "labor.subcontract", "first"))

    def test_outstanding_contracts_compete_for_budget_and_refusal_releases_the_scope(self):
        self.prepare_offer()
        first = self.subcontract
        self.subcontract = {**first, "offerId":"second", "docId":"ops-labor-batch:second", "confirmedAtMillis":32}
        self.books["labor"]["contracts"]["second"] = self.subcontract
        with self.assertRaisesRegex(ValueError, "重复"):
            self.check(self.frame("OFFERED", 32, "bob", "labor.subcontract", "first"))
        source = self.sources[("mfg-tech-ops", "batch")]
        self.sources[("mfg-tech-ops", "other")] = {**source, "batchId":"other"}
        self.subcontract["workId"] = "other"
        with self.assertRaisesRegex(ValueError, "累计额度"):
            self.check(self.frame("OFFERED", 32, "bob", "labor.subcontract", "first"))
        second = self.books["labor"]["contracts"].pop("second")
        self.subcontract = first
        self.check(self.frame("DECLINED", 32, "alice", "labor.decline"))
        self.subcontract = self.books["labor"]["contracts"]["second"] = second
        second.update(workId="batch", confirmedAtMillis=35)
        self.assertEqual(self.check(self.frame("OFFERED", 35, "bob", "labor.subcontract", "first")), [])
        self.assertEqual(self.status, {"job":"DECLINED", "second":"OFFERED"})

    def test_fabricated_report_wrong_worker_and_payment_on_submission_are_rejected(self):
        self.prepare_offer()
        with self.assertRaises(ValueError): self.check(self.frame("ACCEPTED", 40, "nina", "labor.accept"))
        self.check(self.frame("ACCEPTED", 40, "alice", "labor.accept"))
        for field,value in (("totalUnits", 7), ("unitPrice", 5), ("docId", "other")):
            with self.subTest(field=field):
                frame = self.frame("SUBMITTED", 60, "alice", "labor.perform")
                self.subcontract["report"][field] = value
                frame["events"][0]["payload"] = json.dumps(self.subcontract)
                with self.assertRaises(ValueError): self.check(frame)
        frame = self.frame("SUBMITTED", 60, "alice", "labor.perform")
        frame["events"].clear()
        with self.assertRaises(ValueError): self.check(frame)
        frame = self.frame("SUBMITTED", 60, "alice", "labor.perform")
        self.accounts[self.worker]["cash"] = 1
        with self.assertRaises(ValueError): self.check(frame)

    def test_receivable_only_after_successor_signs_and_cash_only_from_operator(self):
        self.prepare_submission()
        report = self.owner_report()
        figures = report["namedLabor"]["manufacturingOperators"]["mfg-tech-ops"]
        self.assertEqual((figures["factoryBatchLaborReceived"], figures["contractsAwaitingReview"],
                          figures["acceptedExpense"], report["namedLabor"]["people"]), ("8.00", 1, "0.00", {}))
        with self.assertRaises(ValueError): self.check(self.frame("COMPLETED", 70, "bob", "labor.approve", "first"))
        self.assertEqual(self.check(self.frame("COMPLETED", 70, "carol", "labor.approve", "next")), [])
        debt = self.owner_report()
        self.assertEqual(debt["owners"][0]["cutoffValuation"], dict(netWorth="3.00", laborReceivable="3.00", investmentNetWorth="0.00"))
        self.assertEqual(debt["namedLabor"]["manufacturingOperators"]["mfg-tech-ops"]["payable"], "3.00")
        flow = dict(flowId="labor-capital:job", taskId="work", commandId="request", position=80, atMillis=80,
                    actorOwnerId="mfg-tech-ops", fromAccountId=self.operator, fromOwnerId="mfg-tech-ops",
                    toAccountId=self.worker, toOwnerId="alice", evidenceRef="labor-report:job", amount=3)
        self.accounts[self.worker]["cash"] += 3
        self.accounts[self.operator]["cash"] -= 3
        event = dict(eventId="labor-capital:job", type=LABOR_PERSONAL_CAPITAL_FLOW, payload=json.dumps(flow))
        frame = self.frame("PAID", 80, "carol", "labor.opsPay", "next", [event])
        event["payload"] = json.dumps({**flow, "fromAccountId": self.payer, "fromOwnerId":"mfg-tech", "actorOwnerId":"mfg-tech"})
        with self.assertRaises(ValueError): self.check(frame)
        event["payload"] = json.dumps(flow)
        receipts = self.check(frame)
        rep = self.owner_report(receipts)
        self.assertEqual(rep["namedLabor"]["people"]["alice"], dict(earned="3.00", receivable="0.00", paidCash="3.00"))
        self.assertEqual(rep["namedLabor"]["companies"], {})
        self.assertEqual(rep["owners"][0]["performance"], dict(timeWeightedReturn="0.00"))
        self.assertEqual(rep["namedLabor"]["manufacturingOperators"]["mfg-tech-ops"]["factoryBatchLaborReceived"], "8.00")
        self.assertEqual(self.accounts[self.payer]["cash"], self.before[self.payer])
        with self.assertRaises(ValueError): self.check(frame)


if __name__ == "__main__":
    unittest.main()
