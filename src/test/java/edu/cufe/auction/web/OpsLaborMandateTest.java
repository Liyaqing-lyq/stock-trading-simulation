package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.NamedLabor;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import static edu.cufe.auction.web.WorldWebMediaHttpTest.*;
import static org.junit.jupiter.api.Assertions.*;

class OpsLaborMandateTest {
    @TempDir Path dir;
    private static final String URL="/api/admin/ops-labor-mandates";

    @Test void recordsThreeIndependentBudgetsAndStrictlyReopensTheSameWorld() throws Exception {
        var file=dir.resolve("v25.journal");
        try(var world=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertTrue(world.snapshot().engineering().orElseThrow().namedLabor().opsMandates().isEmpty());
        }
        String oldBook="{\"contracts\":{},\"lastResults\":{}}";
        assertEquals(oldBook,JSON.writeValueAsString(JSON.readValue(oldBook,NamedLabor.Book.class)));
        byte[] prefix=Files.readAllBytes(file);
        long position;
        try(var world=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var opening=world.snapshot();
            var persons=java.util.List.of("alice","bob","nina");
            for(int i=0;i<OpsLaborMandates.OWNERS.size();i++) {
                String owner=OpsLaborMandates.OWNERS.get(i);
                var grant=new OpsLaborMandates.Grant("grant-"+i,owner,persons.get(i),100,500,new BigDecimal("80"),null);
                long expected=world.snapshot().position();
                assertEquals(expected+1,world.registerOpsLaborMandate(expected,grant));
                assertEquals(expected+1,world.registerOpsLaborMandate(expected,grant));
                var wrongTerms=new OpsLaborMandates.Grant("grant-"+i,owner,persons.get(i),100,500,new BigDecimal("81"),null);
                assertThrows(IllegalStateException.class,()->world.registerOpsLaborMandate(expected,wrongTerms));
                var overlap=new OpsLaborMandates.Grant("overlap-"+i,owner,"omar",499,800,new BigDecimal("10"),null);
                assertThrows(IllegalStateException.class,()->world.registerOpsLaborMandate(expected+1,overlap));
            }
            var cut=world.snapshot();
            var book=cut.engineering().orElseThrow().namedLabor();
            assertEquals(3,book.opsMandates().size());
            for(String owner:OpsLaborMandates.OWNERS) {
                assertTrue(OpsLaborMandates.active(book.opsMandates(),owner,99).isEmpty());
                assertTrue(OpsLaborMandates.active(book.opsMandates(),owner,100).isPresent());
                assertTrue(OpsLaborMandates.active(book.opsMandates(),owner,500).isEmpty());
            }
            assertEquals(opening.accounts(),cut.accounts());
            assertEquals(opening.pending(),cut.pending());
            assertEquals(opening.exchange(),cut.exchange());
            assertThrows(IllegalArgumentException.class,()->world.revokeOpsLaborMandate(cut.position(),"mfg-versa-ops","grant-0"));
            assertThrows(IllegalArgumentException.class,()->world.registerOpsLaborMandate(cut.position(),
                    new OpsLaborMandates.Grant("robot","mfg-tech-ops","mfg-tech",800,900,BigDecimal.TEN,null)));
            position=world.revokeOpsLaborMandate(cut.position(),"mfg-tech-ops","grant-0");
            assertEquals(position,world.revokeOpsLaborMandate(cut.position(),"mfg-tech-ops","grant-0"));
        }
        assertArrayEquals(prefix,Arrays.copyOf(Files.readAllBytes(file),prefix.length));
        try(var reopened=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(position,reopened.snapshot().position());
            var book=reopened.snapshot().engineering().orElseThrow().namedLabor();
            assertEquals(3,book.opsMandates().size());
            assertTrue(OpsLaborMandates.active(book.opsMandates(),"mfg-tech-ops",100).isEmpty());
            assertEquals(new BigDecimal("80.00"),OpsLaborMandates.active(book.opsMandates(),"mfg-versa-ops",100).orElseThrow().budget());
        }
    }

    @Test void adminRegistersNamedTermsAndPersonalSessionCannotRevoke() throws Exception {
        var file=dir.resolve("web.journal");
        var bootstrap=new AtomicReference<>("ops-admin");
        var keys=Files.writeString(dir.resolve("keys"),"sk-ops-offline-fixture-001\nsk-ops-offline-fixture-002\nsk-ops-offline-fixture-003\nsk-ops-offline-fixture-004\nsk-ops-offline-fixture-005");
        try(var routes=SceneRoutes.open(dir);var host=new WorldWebHost(()->new WorldWebHost.Opened(
                ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file),"v25"));
            var server=new WorldWebServer(host,KeySlots.load(keys),routes,0,bootstrap.get(),null,line->{
                if(line.contains("引导凭据"))bootstrap.set(line.substring(line.indexOf('：')+1).trim());
            })) {
            server.start();base=server.baseUrl();cookie=null;
            assertEquals(401,get(URL).statusCode());
            remember(post("/api/session",JSON.createObjectNode().put("bootstrap",bootstrap.get()).toString()));
            var res=get(URL);assertEquals(200,res.statusCode(),res.body());
            var initial=JSON.readTree(res.body());
            assertEquals(3,initial.path("owners").size());
            assertTrue(get("/").body().contains("ops-mandates-panel"));
            assertTrue(get("/ops-mandates.js").body().contains("ops-labor-mandates"));
            ObjectNode add=JSON.createObjectNode().put("ownerId","mfg-tech-ops").put("action","register").put("personPartyId","alice")
                    .put("endsAt","60000").put("budget","75.50").put("expectedPosition",initial.path("position").asText());
            add.putArray("permissions").add("SUBCONTRACT_LABOR");
            assertEquals(400,post(URL,add.deepCopy().put("budget","75.505").toString()).statusCode());
            assertEquals(403,request("POST",URL,add.toString(),"https://visitor.invalid",true).statusCode());
            var signed=post(URL,add.toString());assertEquals(200,signed.statusCode(),signed.body());
            assertEquals(signed.body(),post(URL,add.toString()).body());
            assertEquals(409,post(URL,add.deepCopy().put("budget","8.00").toString()).statusCode());
            var cut=JSON.readTree(signed.body());
            var g=cut.at("/owners/0/grants/0");
            assertEquals("alice",g.path("personPartyId").asText());assertEquals("75.50",g.path("budget").asText());
            ObjectNode revoke=JSON.createObjectNode().put("expectedPosition",cut.path("position").asText())
                    .put("action","revoke").put("ownerId","mfg-tech-ops").put("grantId",g.path("grantId").asText());
            assertEquals(400,post(URL,revoke.deepCopy().put("ownerId","mfg-versa-ops").toString()).statusCode());
            assertEquals(200,post(URL,revoke.toString()).statusCode());
            assertEquals(200,post(URL,revoke.toString()).statusCode());
            remember(post("/api/session/person","{\"personId\":\"alice\"}"));
            assertEquals(403,get(URL).statusCode());
            assertEquals(403,post(URL,revoke.toString()).statusCode());
        }
    }
}
