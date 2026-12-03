package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import edu.cufe.auction.world.DecisionRun;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 经正式研究调度和取证包装器，向本机回环响应器核对实际发送的角色合同。 */
class BoardAttendanceResearchProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path dir;

    @ParameterizedTest @ValueSource(strings={"bob","nina"})
    void standardV25ResearchCallKeepsOnlyThePersonsBoardTools(String person) throws Exception {
        var sent = new AtomicReference<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/chat/completions",exchange -> {
            try {
                JsonNode request=JSON.readTree(exchange.getRequestBody());
                sent.compareAndSet(null,request);
                String body=request.at("/messages/1/content").asText();
                var wait=JSON.createObjectNode().put("tool","role.wait");
                wait.putObject("args");
                wait.putObject("decision").put("objective",JSON.readTree(body).at("/engineering/deliberation/objectives/0/id").asText())
                        .put("basis","等待下一次本人复核").put("reviewAfterMillis",60_000);
                var response=JSON.createObjectNode().put("id","loopback-board-observation").put("model","deepseek-flash");
                response.putArray("choices").addObject().put("index",0).put("finish_reason","stop")
                        .putObject("message").put("role","assistant").put("content",wait.toString());
                response.putObject("usage").put("prompt_tokens",1000).put("completion_tokens",40).put("total_tokens",1040);
                byte[] bytes=JSON.writeValueAsBytes(response);
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally { exchange.close(); }
        });
        server.start();
        Path out=dir.resolve("run"), config=dir.resolve("config.json");
        var settings=new AutonomousLifecycleProbe.Config("TEN_COMPANY_BOARD_AUDIENCE_STUDY",1,1,
                86_400_000L,3_600_000L,null,"local-research-probe",List.of(person));
        JSON.writeValue(config.toFile(),settings);
        try {
            URI local=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/chat/completions");
            AutonomousLifecycleProbe.run(out,config,() -> new LiveDecisionProvider(slot -> new DeepSeekClient(() -> "sk-fixture-aaaaaaaaaaaaaaaa",local)));
        } finally { server.stop(0); }
        var archived=JSON.readTree(out.resolve("call-1.json").toFile());
        assertNotNull(sent.get(),"回环响应器应收到研究驱动冻结的第一份请求");
        assertEquals(archived.required("inputText").asText(),sent.get().at("/messages/1/content").asText());
        assertEquals(Files.readString(out.resolve("system-prompt.txt")),sent.get().at("/messages/0/content").asText());
        JsonNode input=JSON.readTree(archived.required("inputText").asText());
        assertEquals(person,input.required("person").asText());
        assertTrue(input.at("/engineering/contactHistory/contract").asText().contains("私信或采访此人可在顶层附"));
        assertTrue(input.at("/engineering/marketDecisionFacts").isMissingNode());
        assertTrue(input.at("/engineering/founderTradingMandate").isMissingNode());
        var reply=JSON.readTree(out.resolve("reply-1.json").toFile());
        var evidence=JSON.readTree(out.resolve("provider-1.json").toFile());
        assertEquals(archived.required("actionId"),reply.at("/reply/actionId"));
        assertEquals(archived.required("attemptId"),evidence.required("attemptId"));
        assertEquals("loopback-board-observation",evidence.required("requestId").asText());
        assertEquals("COMPLETE",evidence.required("outcome").asText());
        JsonNode attend=null;
        for (var tool : input.required("tools")) if ("board.attend".equals(tool.path("name").asText())) attend=tool;
        if ("bob".equals(person)) {
            assertFalse(input.at("/engineering/directorships").isEmpty());
            assertEquals(DecisionRun.BOARD_ATTENDANCE_V1,input.at("/engineering/boardAttendancePolicy").asText());
            assertEquals(DecisionRun.FUND_OFFICE_CONTEXT_V1,input.at("/engineering/fundOfficeContextPolicy").asText());
            assertNotNull(attend);
            assertTrue(attend.required("parameters").findValuesAsText("name").contains("recused"));
        } else {
            assertTrue(input.at("/engineering/directorships").isEmpty());
            assertNull(attend,"非董事不得获得董事到会工具");
            assertTrue(input.at("/engineering/boardAttendancePolicy").isMissingNode());
            assertTrue(input.at("/engineering/fundOfficeContextPolicy").isMissingNode());
        }
    }
}
