package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.*;
import edu.cufe.auction.world.composed.NamedLaborFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.web.WorldWebMediaHttpTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalWealthHttpTest {
    @TempDir Path dir;

    private static void act(WorldRuntime world,String person,String tool,String id,ObjectNode args) throws Exception {
        var scheduled=world.scheduleNamedLabor(world.openRoleSession(person),world.snapshot().timeMillis(),id,tool,args);
        world.advanceTo(Long.parseLong(scheduled.get("dueTimeMillis")));
    }

    private static JsonNode read(String path) throws Exception {
        var response=get(path);
        assertEquals(200,response.statusCode(),response.body());
        return JSON.readTree(response.body());
    }

    private static String observe(WorldRuntime world,String id) throws Exception {
        var route=new DecisionModel.Route("governance","key-1","deepseek-flash",1,10,1_000_000L,2048,1);
        world.openDecisions("historical-"+id,List.of(new DecisionRun.Request("alice",id,"wake",route,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V1)));
        var call=world.dispatchLiveDecision("dispatch-"+id,id).call();
        String digest=world.snapshot().decisions().orElseThrow().state().decisions().stream().filter(decision->decision.actionId().equals(id)).findFirst().orElseThrow().inputDigest();
        var reply=JSON.createObjectNode().put("tool","role.wait");
        reply.putObject("decision").put("objective",JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis","等待本人复查。").put("reviewAfterMillis",60000);
        world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(new DecisionModel.Reply(call.runId(),id,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),reply.toString(),DecisionModel.Usage.unknownCost(1,1,1),"fixture")));
        world.drainDecisionCallbacks();
        return digest;
    }

    @Test void unpaidWorkerHasAVisibleTotalBeforeOpeningAndHerPaidHistoryRemainsPrivateAndFixed() throws Exception {
        var fixture=NamedLaborFixture.prepare(dir);
        String digest, beforeDigest; long unpaid, paid;
        var ref=JSON.createObjectNode().put("offerId","wealth-review");
        try(var world=fixture.open()) {
            world.beginDecisionSession("freeze-worker-wealth");
            beforeDigest=observe(world,"before-offer");
            long now=world.snapshot().timeMillis();
            act(world,"bob","labor.propose","offer",ref.deepCopy().put("companyPartyId","eng-a").put("workerPartyId","alice")
                    .put("opportunityId","A2").put("wage","75.00").put("acceptByMillis",now+900000).put("deliverByMillis",now+3600000));
            act(world,"alice","labor.accept","accept",ref);
            NamedLaborFixture.read(world,"alice","engineering-opportunity:A2");
            act(world,"alice","labor.perform","check",ref.deepCopy().put("unitPrice","50.00").put("totalUnits",40)
                    .put("findings","核对A2的单价与工程量。"));
            unpaid=world.snapshot().position();
            digest=observe(world,"after-delivery");
        }
        var token=new AtomicReference<>("wealth-http");
        var keys=Files.writeString(dir.resolve("keys"),"sk-wealth-fixture-0001\nsk-wealth-fixture-0002\nsk-wealth-fixture-0003\nsk-wealth-fixture-0004\nsk-wealth-fixture-0005");
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->new WorldWebHost.Opened(fixture.open(),"labor-branch"));
            var server=new WorldWebServer(host,KeySlots.load(keys),routes,0,token.get(),null,line->{
                if(line.contains("引导凭据"))token.set(line.substring(line.indexOf('：')+1).trim());
            })) {
            server.start();base=server.baseUrl();cookie=null;
            remember(post("/api/session",JSON.createObjectNode().put("bootstrap",token.get()).toString()));
            var overview=read("/api/admin/view").path("owners");
            var ownerPage=read("/api/admin/performance").at("/owners/rows");
            for (var rows : List.of(overview,ownerPage)) {
                var all=java.util.stream.StreamSupport.stream(rows.spliterator(),false).toList();
                var worker=all.stream().filter(row->"alice".equals(row.path("ownerId").asText())).findFirst().orElseThrow();
                assertEquals("75.00",worker.at("/personalWealth/totalNetWorth").asText());
                assertEquals("0.00",worker.at("/personalWealth/investmentNetWorth").asText());
            }
            remember(post("/api/session/person",JSON.createObjectNode().put("personId","alice").toString()));
            var me=read("/api/me/view");
            for (var account : me.path("accounts")) assertNotEquals("PERSONAL",account.path("kind").asText());
            assertEquals("0.00",me.at("/personalWealth/investmentNetWorth").asText());
            assertEquals("75.00",me.at("/personalWealth/laborReceivable").asText());
            assertEquals("75.00",me.at("/personalWealth/totalNetWorth").asText());
            assertFalse(me.path("personalWealth").has("position"));
            assertEquals(403,get("/api/admin/performance").statusCode());
        }
        try(var world=fixture.open()){
            var opened=PersonalOrderDesk.openAccount(world,"alice",world.snapshot().timeMillis(),"wealth-account");
            world.advanceTo(Long.parseLong(opened.get("dueTimeMillis")));
            act(world,"bob","labor.pay","pay",ref);
            paid=world.snapshot().position();
        }
        token.set("wealth-paid");
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->new WorldWebHost.Opened(fixture.open(),"labor-branch"));
            var server=new WorldWebServer(host,KeySlots.load(keys),routes,0,token.get(),null,line->{
                if(line.contains("引导凭据"))token.set(line.substring(line.indexOf('：')+1).trim());
            })) {
            server.start();base=server.baseUrl();cookie=null;
            remember(post("/api/session",JSON.createObjectNode().put("bootstrap",token.get()).toString()));
            var history=post("/api/admin/performance-history",JSON.createObjectNode().put("ownerId","alice").put("startPosition",unpaid).put("endPosition",paid).toString());
            assertEquals(200,history.statusCode(),history.body());
            var admin=JSON.readTree(history.body());
            assertEquals("75.00",admin.at("/startPersonalWealth/laborReceivable").asText());
            assertEquals("0.00",admin.at("/endPersonalWealth/laborReceivable").asText());
            assertEquals("75.00",admin.at("/endPersonalWealth/investmentNetWorth").asText());
            assertEquals(admin.at("/startPersonalWealth/totalNetWorth"),admin.at("/endPersonalWealth/totalNetWorth"));
            remember(post("/api/session/person",JSON.createObjectNode().put("personId","alice").toString()));
            var me=read("/api/me/view");assertEquals(admin.at("/endPersonalWealth"),me.path("personalWealth"));
            var personalHistory=read("/api/me/portfolio-history?digest="+digest);
            assertEquals(admin.at("/startPersonalWealth"),personalHistory.path("personalWealth"));
            var beforeOffer=read("/api/me/portfolio-history?digest="+beforeDigest);
            assertFalse(beforeOffer.has("personalWealth"));
            cookie=null;remember(post("/api/session",JSON.createObjectNode().put("bootstrap",token.get()).toString()));
            remember(post("/api/session/person",JSON.createObjectNode().put("personId","omar").toString()));
            assertFalse(read("/api/me/view").has("personalWealth"));
            assertEquals(404,get("/api/me/portfolio-history?digest="+digest).statusCode());
        }
    }
}
