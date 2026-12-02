import copy
import json
import unittest

from audit_ten_company_run import (PERSONAL_ACCOUNT_OPENED, PERSONAL_PROPERTY_REGISTERED, personal_account_openings,
                                   personal_property_registrations)
from audit_ten_company_market import market_request
from report_owner_performance import add_registered_properties
from report_labor_performance import add_labor


class VoluntaryPropertyAuditTest(unittest.TestCase):
    def setUp(self):
        self.person = "aged-company-director-2"
        self.owner = "person-property:" + self.person
        self.registry = {"parties": [{"partyId": p, "kind": "PERSON"} for p in (self.person, "alice", "research-system")],
                         "owners": [{"ownerId": "alice", "partyId": "alice", "kind": "PERSON"}]}
        self.r = {"personPartyId": self.person, "ownerId": self.owner, "position": 3, "timeMillis": 50}
        self.confirmed = {}

    def register(self, r, current, accounts=None, events=True):
        request = json.dumps(dict(personPartyId=r["personPartyId"], observedMillis=47))
        frame = dict(runId="web-ten-company-autonomy-v25", position=3, result="PERSONAL_PROPERTY_REGISTERED",
                     commandId="task:work", commandContent=request,
                     events=[dict(type=PERSONAL_PROPERTY_REGISTERED, eventId="property-registration:"+r["personPartyId"], payload=json.dumps(r)),
                             dict(type="TASK_COMPLETED_V1", eventId="task-completed:work", payload=request)] if events else [])
        return personal_property_registrations(frame, 50, self.registry, self.confirmed, current, accounts or {})

    def test_registration_matches_one_new_eligible_person_and_precedes_an_independent_zero_account(self):
        account = "PERSON-SEC-" + self.person
        opened = dict(self.r, accountId=account, position=4, timeMillis=70)
        frame = dict(runId="web-ten-company-autonomy-v25", position=4,
                     events=[dict(type=PERSONAL_ACCOUNT_OPENED, payload=json.dumps(opened))])
        args = (frame, 70, self.registry, set(), {account:dict(cash=0,ownerId=self.owner)}, [dict(accountId=account,personPartyId=self.person)])
        with self.assertRaises(ValueError):
            personal_account_openings(*args, self.confirmed)
        self.assertEqual(self.register(self.r, {self.person:self.r}), [self.r])
        self.assertEqual(personal_account_openings(*args, self.confirmed), [opened])
        self.assertEqual(self.register(self.r, {self.person:self.r}, events=False), [])
        with self.assertRaises(ValueError):
            self.register(self.r, {self.person:self.r})
        with self.assertRaises(ValueError):
            self.register(self.r, {}, events=False)
        with self.assertRaises(ValueError):
            self.register(self.r, {self.person:{**self.r,"timeMillis":5}}, events=False)

    def test_rejects_implicit_ownership_identity_collisions_and_funded_registration(self):
        for person,owner in [(self.person,"not-canonical"), ("alice","person-property:alice"),
                             ("research-system","person-property:research-system"), ("unknown","person-property:unknown")]:
            with self.subTest(person=person):
                r=dict(self.r, personPartyId=person, ownerId=owner)
                with self.assertRaises(ValueError): self.register(r, {person:r})
        with self.assertRaises(ValueError): self.register(self.r,{self.person:self.r}, accounts={"cash":dict(ownerId=self.owner)})
        with self.assertRaises(ValueError): self.register(self.r,{self.person:self.r},events=False)
        self.registry["owners"].append({"ownerId":self.owner,"kind":"ORGANIZATION","partyId":"company"})
        with self.assertRaises(ValueError): self.register(self.r,{self.person:self.r})

    def test_market_order_uses_real_owner_id_distinct_from_the_person(self):
        decision = dict(taskId="my-buy", dueMillis=90, actor=self.person)
        native = dict(type="MARKET", actorOwnerId=self.owner, accountId="PERSON-SEC-"+self.person)
        task = dict(taskId="my-buy", kind="EXCHANGE_ORDER_V1", dueTimeMillis=90, payload=json.dumps(native))
        self.assertEqual(market_request(decision, [task], self.owner), native)
        with self.assertRaises(ValueError):
            market_request(decision, [task], "alice")

    def test_cutoff_has_no_retroactive_opening_value_and_labor_receivable_is_additional(self):
        from decimal import Decimal as D
        native={"runId":"r","journalSHA256":"s","lastPosition":8,"daysWithConfirmedFrames":{0:{"capitalFlows":[]}}}
        original={"kind":"PERSON","partyId":"alice","ownerId":"alice","openingValuation":{"netWorth":"0.00"}}
        report={"runId":"r","endPosition":8,"journalSha256":"s","accounts":[],"owners":[original.copy()],"performanceBasis":"期间收益"}
        add_registered_properties(report, native)
        self.assertEqual(report["owners"], [original])
        new={"kind":"PERSON","partyId":self.person,"ownerId":self.owner,"openingValuation":None,
             "cutoffValuation":{"netWorth":"0.00"},"performance":{"status":"NON_POSITIVE_EQUITY","returnRate":None,"segmentCount":5}}
        report["owners"].append(new)
        with self.assertRaises(ValueError): add_registered_properties(report,native)
        native["daysWithConfirmedFrames"][0]["personalPropertyRegistrations"]=[self.r]
        add_registered_properties(report,native)
        self.assertIsNone(new["openingValuation"])
        self.assertEqual((new["performanceStartPosition"], new["registrationNetWorth"]), (3,"0.00"))
        contract=dict(offerId="one-cent",companyPartyId="eng-a",status="COMPLETED",wage=D("0.01"),
                      workerOwnerId=self.owner,workerPartyId=self.person,docId="doc",version=1,
                      report=dict(reportId="labor-report:one-cent",authorPartyId=self.person,docId="doc",version=1))
        add_labor(report,dict(native,namedLaborContracts=[contract]))
        self.assertEqual(new["cutoffValuation"],dict(netWorth="0.01",investmentNetWorth="0.00",laborReceivable="0.01"))
        self.assertEqual((new["netWorthChange"],new["performance"]["returnRate"]),("0.01",None))
        mismatch=copy.deepcopy(report)
        mismatch["owners"][1]["partyId"]="nina"
        with self.assertRaises(ValueError): add_registered_properties(mismatch,native)


if __name__ == "__main__":
    unittest.main()
