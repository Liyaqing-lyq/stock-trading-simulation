package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.world.WorldRuntimeHistoricalInformationCacheTest.field;
import static org.junit.jupiter.api.Assertions.*;

/** 同一带来源的真实采访任务在热读、冷读、撤权与来源被替换时分别复核。 */
class InterviewCitationObservationTest {
    @TempDir Path directory;
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Speech(PendingTask task, long cutoff, Object current, Method compute) {
        Object complete(WorldRuntime world, Object state) throws Exception { return compute.invoke(world,state,task); }
    }

    private static Speech schedule(WorldRuntime world) throws Exception {
        String request=InterviewSourceBasisTest.readyAnswer(world);
        var args=InterviewSourceBasisTest.args(request);
        var basis=JSON.createObjectNode().put("kind","READ_SOURCE");
        basis.putArray("sources").addObject().put("docId",InterviewSourceBasisTest.A1).put("version",1);
        args.set("sourceBasis",basis);
        var action=PersonalMarketTest.decide(world,"investor","sourced-answer","interview.speak",args);
        var task=world.snapshot().pending().stream().filter(t->t.taskId().equals(action.taskId())).findFirst().orElseThrow();
        var wrapper=JSON.readTree(JSON.readTree(task.payload()).required("body").textValue());
        Object current=field("state").get(world);
        Method compute=WorldRuntime.class.getDeclaredMethod("computeInterviewFrame",current.getClass(),PendingTask.class);
        compute.setAccessible(true);
        return new Speech(task,wrapper.required("observedPosition").longValue(),current,compute);
    }

    @Test void warmAndColdFramesMatchAndOnlyColdWalksHistory() throws Exception {
        try (var world=ComposedIndustryScenario.openEditorialSourceTenCompanyStudy(directory.resolve("warm.journal"))) {
            Speech speech=schedule(world);
            var source=new WorldRuntimeHistoricalInformationCacheTest.CountingSource((CommitSource) field("commitSource").get(world));
            field("commitSource").set(world,source);
            Object warm=speech.complete(world,speech.current());
            assertTrue(JSON.valueToTree(warm).required("accepted").asBoolean());
            assertEquals(List.of(speech.cutoff()),source.reads);
            ((Map<?,?>)field("interviewCitations").get(world)).clear();
            source.reads.clear();
            Object cold=speech.complete(world,speech.current());
            assertTrue(source.reads.contains(1L));
            assertArrayEquals(JSON.writeValueAsBytes(warm),JSON.writeValueAsBytes(cold));
        }
    }

    @Test void currentVisibilityAndOriginalFingerprintStillBindTheSpeaker() throws Exception {
        try (var world=ComposedIndustryScenario.openEditorialSourceTenCompanyStudy(directory.resolve("permissions.journal"))) {
            Speech speech=schedule(world);
            var codec=(ObjectMapper)field("decisionMapper").get(world);
            JsonNode state=codec.valueToTree(speech.current());
            for (var doc:state.at("/information/information/documents")) {
                if (doc.required("docId").asText().equals(InterviewSourceBasisTest.A1))
                    ((ObjectNode)doc.required("audience")).put("kind","DIRECT").put("partyId","rita");
            }
            Object revoked=codec.treeToValue(state,speech.current().getClass());
            JsonNode outcome=JSON.valueToTree(speech.complete(world,revoked));
            assertFalse(outcome.required("accepted").asBoolean());
            assertEquals("INTERVIEW_SOURCE_UNAVAILABLE",outcome.required("reason").asText());

            var source=new WorldRuntimeHistoricalInformationCacheTest.CountingSource((CommitSource)field("commitSource").get(world));
            var original=source.delegate.commitAt(speech.cutoff()).orElseThrow();
            source.changed.put(speech.cutoff(),new WorldCommit(original.schemaVersion(),original.position(),original.runId(),
                    original.commandId(),original.commandContent(),original.result()+"-changed",original.events()));
            field("commitSource").set(world,source);
            var failure=assertThrows(InvocationTargetException.class,()->speech.complete(world,speech.current()));
            assertInstanceOf(IOException.class,failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("采访观察帧发生变化"));
            source.changed.put(speech.cutoff(),source.delegate.commitAt(speech.cutoff()+1).orElseThrow());
            failure=assertThrows(InvocationTargetException.class,()->speech.complete(world,speech.current()));
            assertTrue(failure.getCause().getMessage().contains("采访发言原观察位置不符"));
        }
    }

    @Test void anotherPersonsReadingAndAnotherObservationTimeCannotAuthorizeTheSameReferences() throws Exception {
        try (var world=ComposedIndustryScenario.openEditorialSourceTenCompanyStudy(directory.resolve("speaker.journal"))) {
            Speech speech=schedule(world);
            Method check=Arrays.stream(WorldRuntime.class.getDeclaredMethods())
                    .filter(m->m.getName().equals("interviewSourcesAvailable")).findFirst().orElseThrow();
            check.setAccessible(true);
            var body=(ObjectNode)JSON.readTree(JSON.readTree(speech.task().payload()).required("body").textValue());
            var basis=JSON.treeToValue(JSON.readTree(body.required("body").textValue()).required("sourceBasis"),InterviewSourceBasis.class);
            Object original=JSON.treeToValue(body,check.getParameterTypes()[1]);
            assertEquals(false,check.invoke(world,speech.current(),original,"sam",basis,speech.task().dueTimeMillis()));
            body.put("observedAtMillis",body.required("observedAtMillis").longValue()-1);
            Object changed=JSON.treeToValue(body,check.getParameterTypes()[1]);
            var failure=assertThrows(InvocationTargetException.class,
                    ()->check.invoke(world,speech.current(),changed,"investor",basis,speech.task().dueTimeMillis()));
            assertTrue(failure.getCause().getMessage().contains("采访发言原观察时刻不符"));
        }
    }
}

