package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.BranchOrigin;
import edu.cufe.auction.world.BranchProfile;
import edu.cufe.auction.world.WorldRuntime;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicReference;
import static edu.cufe.auction.web.WorldWebMediaHttpTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalPropertyIdentityHttpTest {
    @TempDir Path dir;
    private static final String ME="/api/me/property-identity",ADMIN="/api/admin/property-identities";
    private final AtomicReference<String> token=new AtomicReference<>("fixture-identity");
    private JsonNode read(String path) throws Exception {
        var response=get(path);assertEquals(200,response.statusCode(),response.body());return JSON.readTree(response.body());
    }
    private void admin() throws Exception {
        cookie=null;
        remember(post("/api/session",JSON.createObjectNode().put("bootstrap",token.get()).toString()));
    }
    private void person(String id) throws Exception {
        admin();remember(post("/api/session/person", JSON.createObjectNode().put("personId",id).toString()));
    }
    private WorldWebServer server(WorldWebHost host,SceneRoutes routes) throws Exception {
        var keys=Files.writeString(dir.resolve("keys"),"sk-private-identity-0001\nsk-private-identity-0002\nsk-private-identity-0003\nsk-private-identity-0004\nsk-private-identity-0005");
        var server=new WorldWebServer(host,KeySlots.load(keys),routes,0,token.get(),null,line->{
            if(line.contains("引导凭据"))token.set(line.substring(line.indexOf('：')+1).trim());
        });server.start();base=server.baseUrl();cookie=null;return server;
    }
    private static JsonNode row(JsonNode data,String person) {
        for(var n:data.required("persons"))if(n.path("personPartyId").asText().equals(person))return n;
        return null;
    }
    private void submit(WorldWebHost host,com.fasterxml.jackson.databind.node.ObjectNode command) throws Exception {
        var desk=read("/api/me/orders");
        command.put("observedMillis",desk.required("observedMillis").asText());
        var response=post("/api/me/orders",command.toString());
        assertEquals(200,response.statusCode(),response.body());
        host.advance(host.adminSnapshot().position(),JSON.readTree(response.body()).required("dueTimeMillis").asLong());
    }

    @Test void registeredPersonTradesWithOwnFundsAndAppearsInTheQuoteChartAndCompetition() throws Exception {
        var file=dir.resolve("shareholder.journal");
        String who="aged-company-director-1",owner="person-property:"+who,account="PERSON-SEC-"+who;
        WorldRuntime.BranchReceipt branch; BranchProfile profile;
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            w.advanceTo(34_500_000);profile=w.profile();
            branch=w.createBranch("registered-shareholder",w.snapshot().position(),BranchOrigin.Kind.GOD_TAKEOVER,"本人交易网页专项");
        }
        byte[] original=Files.readAllBytes(file);
        var nativeWorld=new AtomicReference<WorldRuntime>();
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->{
                var world=WorldRuntime.openBranch(branch.childFile(),id->branch.sealedPrefix(),profile,branch.profileDigest());
                nativeWorld.set(world);return new WorldWebHost.Opened(world,"registered-shareholder");
            },routes,(call,timeout)->{throw new AssertionError("网页专项无需模型调用");});var server=server(host,routes)){
            person(who);var before=read(ME);
            var register=post(ME,JSON.createObjectNode().put("commandId","identity")
                    .put("observedMillis",before.required("timeMillis").asText()).toString());
            assertEquals(200,register.statusCode(),register.body());
            host.advance(host.adminSnapshot().position(),JSON.readTree(register.body()).required("dueTimeMillis").asLong());
            admin();assertFalse(read("/api/admin/course").required("rows").toString().contains(owner));
            person(who);submit(host,JSON.createObjectNode().put("action","OPEN_ACCOUNT").put("commandId","securities"));
            assertEquals("0.00",read("/api/me/view").at("/accounts/0/cash").asText());
            assertEquals(account,read("/api/me/orders").at("/accounts/0").asText());
            assertTrue(host.liveCapabilities().persons().stream().anyMatch(p->who.equals(p.personPartyId())&&p.scenes().contains("trading")));
            var security=host.call(()->{
                var w=nativeWorld.get();var s=w.snapshot();
                assertTrue(WorldWebHost.marketParticipants(s.roles().orElseThrow().access(),s.timeMillis()).contains(who));
                var issuer=w.openingRegistry().orElseThrow().securities().stream()
                        .filter(i->"eng-a".equals(i.issuerOrganizationId())).findFirst().orElseThrow();
                w.scheduleCapitalFlow("fund","fund",s.timeMillis()+1,"nina","HOUSE-NINA",account,issuer.initialReferencePrice(),1,"受控测试具名资本转入");
                w.advanceTo(s.timeMillis()+2);
                return issuer;
            });
            var order=JSON.createObjectNode().put("action","LIMIT").put("symbol",security.symbol())
                    .put("limitPrice",security.initialReferencePrice().toPlainString()).put("quantity","1");
            person("nina");submit(host,order.deepCopy().put("accountId","HOUSE-NINA").put("side","SELL").put("commandId","ask"));
            person(who);submit(host,order.deepCopy().put("accountId",account).put("side","BUY").put("commandId","bid"));
            assertEquals("FILLED",read("/api/me/orders").at("/receipts/0/status").asText());
            var quote=post("/api/me/view",JSON.createObjectNode().put("symbol",security.symbol()).put("period","minute").toString());
            assertEquals(200,quote.statusCode(),quote.body());var view=JSON.readTree(quote.body());
            assertTrue(view.required("portfolios").toString().contains(owner));
            assertEquals(account,view.at("/holdings/0/accountId").asText());
            assertEquals("1",view.at("/holdings/0/quantity").asText());
            assertEquals("1",view.at("/publicMarketBars/bars/0/volume").asText());
            assertEquals(security.initialReferencePrice(),new BigDecimal(view.at("/publicMarketBars/bars/0/close").asText()));
            person("nina");assertFalse(read("/api/me/view").required("accounts").toString().contains(account));
            admin();var course=read("/api/admin/course").required("rows");
            assertTrue(course.findParents("owner").stream().anyMatch(r->owner.equals(r.path("owner").asText())
                    && "成交股数".equals(r.path("category").asText()) && "1".equals(r.path("value").asText())));
            var risk=read("/api/admin/world-exposure").required("groups").findParents("ownerId").stream()
                    .filter(r->owner.equals(r.path("ownerId").asText())).findFirst().orElseThrow();
            assertEquals("1",risk.required("cells").required(security.symbol()).required("quantity").asText());
        }
        assertArrayEquals(original,Files.readAllBytes(file));
    }
    @Test void onlyThePersonAppliesAndBothSidesReadTheConfirmedCut() throws Exception {
        var file=dir.resolve("parent.journal");
        BranchProfile profile;WorldRuntime.BranchReceipt branch;
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)){
            w.advanceTo(34_500_000);profile=w.profile();
            branch=w.createBranch("identity-web",w.snapshot().position(),BranchOrigin.Kind.GOD_TAKEOVER,"本人自愿登记专项");
        }
        byte[] parent=Files.readAllBytes(file);
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->new WorldWebHost.Opened(
                WorldRuntime.openBranch(branch.childFile(),id->branch.sealedPrefix(),profile,branch.profileDigest()),"identity-web"));
            var server=server(host,routes)){
            assertEquals(401,get(ME).statusCode());admin();var opening=read(ADMIN);
            assertEquals(61,opening.required("persons").size());
            int eligible=0,previous=0;String applicant=null,other=null;
            for(var n:opening.required("persons")){
                if(n.path("status").asText().equals("ELIGIBLE")){
                    eligible++;if(applicant==null)applicant=n.required("personPartyId").asText();else other=n.required("personPartyId").asText();
                }
                if(n.path("status").asText().equals("OPENING"))previous++;
            }
            assertEquals(49,eligible);assertEquals(12,previous);assertNotNull(other);
            assertNotEquals(200,post(ADMIN,"{}").statusCode());assertEquals(403,post(ME,"{}").statusCode());
            assertTrue(get("/").body().contains("property-person-register"));assertTrue(get("/property-identity.js").body().contains("/api/me/property-identity"));
            person(applicant);assertEquals(403,get(ADMIN).statusCode());var first=read(ME);
            assertEquals(applicant,first.required("personPartyId").asText());assertEquals("ELIGIBLE",first.required("status").asText());
            assertTrue(first.required("workDurationMillis").asLong()>0);assertFalse(first.hasNonNull("ownerId"));
            var body=JSON.createObjectNode().put("observedMillis",first.required("timeMillis").asText()).put("commandId","self-registration");
            assertEquals(400,get(ME+"?personId="+other).statusCode());
            assertEquals(400,post(ME,body.deepCopy().put("personPartyId",other).toString()).statusCode());
            assertEquals(403,request("POST",ME,body.toString(),"https://cross-origin.invalid",true).statusCode());
            var sent=post(ME,body.toString());assertEquals(200,sent.statusCode(),sent.body());
            assertEquals(200,post(ME,body.toString()).statusCode());
            var pending=read(ME);assertEquals("PENDING",pending.required("status").asText());
            long due=JSON.readTree(sent.body()).required("dueTimeMillis").asLong();
            assertEquals(due,pending.required("pendingDueMillis").asLong());
            assertEquals(first.required("timeMillis").asLong()+first.required("workDurationMillis").asLong(),due);
            host.advance(host.adminSnapshot().position(),due);
            var joined=read(ME);assertEquals("REGISTERED",joined.required("status").asText());
            String owner=joined.required("ownerId").asText();assertFalse(owner.isBlank());
            assertEquals("0.00",read("/api/me/view").at("/personalWealth/totalNetWorth").asText());
            assertEquals("ELIGIBLE",read(ME+"?position="+first.required("position").asText()).required("status").asText());
            assertEquals("PENDING",read(ME+"?position="+pending.required("position").asText()).required("status").asText());
            assertEquals(0,read("/api/me/orders").required("accounts").size());
            assertTrue(read("/api/me/orders").path("canOpenAccount").asBoolean());
            person(other);assertEquals("ELIGIBLE",read(ME).required("status").asText());
            admin();assertEquals("REGISTERED",row(read(ADMIN),applicant).required("status").asText());
            assertFalse(row(read(ADMIN+"?position="+first.required("position").asText()),applicant).hasNonNull("ownerId"));
            JsonNode valuation=null;
            int page=1;
            while (valuation==null) {
                var overview=read("/api/admin/performance?ownerPage="+page);
                for (var entry:overview.at("/owners/rows")) if (owner.equals(entry.path("ownerId").textValue())) valuation=entry;
                if (page>=overview.required("ownerPages").intValue()) break;
                page++;
            }
            assertNotNull(valuation);assertEquals("PERSON",valuation.required("kind").asText());
            assertEquals("0.00",valuation.at("/personalWealth/totalNetWorth").asText());
            var range=JSON.createObjectNode().put("ownerId",owner).put("startPosition",joined.required("registeredPosition").asText())
                    .put("endPosition",joined.required("position").asText());
            var history=post("/api/admin/performance-history",range.toString());
            assertEquals(200,history.statusCode(),history.body());
            assertEquals("0.00",JSON.readTree(history.body()).at("/endPersonalWealth/totalNetWorth").asText());
            assertFalse(host.adminSnapshot().accounts().stream().anyMatch(account->owner.equals(account.ownerId())));
        }
        assertArrayEquals(parent,Files.readAllBytes(file));
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->new WorldWebHost.Opened(
                ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file),"web-ten-company-autonomy-v25"));var server=server(host,routes)){
            admin();var rows=read(ADMIN);String who=null;
            for(var n:rows.required("persons"))if("ELIGIBLE".equals(n.path("status").asText())){who=n.required("personPartyId").asText();break;}
            assertNotNull(who);person(who);var own=read(ME);
            assertEquals(403,post(ME,JSON.createObjectNode().put("observedMillis",own.required("timeMillis").asText()).put("commandId","original-write").toString()).statusCode());
        }
        assertArrayEquals(parent,Files.readAllBytes(file));
    }
}
