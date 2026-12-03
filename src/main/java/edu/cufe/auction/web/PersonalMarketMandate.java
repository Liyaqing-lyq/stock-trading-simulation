package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.RunManifest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/** 市场重点运行的个人投资取向，只用于符合本人冻结观察的真实提供方请求。 */
record PersonalMarketMandate(String person, String account, String preference) {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE = "market-focus-households-v1";
    private static final String LIMIT = "personal.order.limit";
    private static final String COMMON = """
            市场重点运行的个人投资委托。开市时，请先核对本人生活计划所需现金、可用交易现金、可卖股数、在途委托和公开报价，再判断当前最值得做的事。保留原有岗位职责、工作时段和休息选择。
            按自己的收益及流动性需求选标的、方向、数量、限价和复查时点。看得见的对手价合算时可接受；没有对手报价时，也可依据公开参考、价格带和本人已读信息挂出愿意长期承担的限价。开局估值和挂单不是成交。
            核对停牌、未成交占用和本人能卖的库存，买入金额限扣除生活预留后的本人可用余款。已有合适委托时可保留。用原有个人证券工具或选择生活、岗位、阅读、等待等其他合法事项，自行确定要复查的条件。
            """;
    private static final Map<String, PersonalMarketMandate> PROFILES = Map.of(
            "investor", new PersonalMarketMandate("investor", "INV",
                    "给旧房分段维修留足首笔现金，余款可作中期价值投资。比较已读经营披露与可见价格，给盈利质量和单一持仓集中度留安全余量。分批调整，必要时检验卖出所得能否改善维修预算。"),
            "nina", new PersonalMarketMandate("nina", "HOUSE-NINA",
                    "以换租的现金缺口和支付期限管理短期流动性。查看已有委托的剩余股数，权衡等待与及时回款的代价，按可卖库存分批处理；缓冲充足时再评价重新配置资产的收益。"),
            "omar", new PersonalMarketMandate("omar", "HOUSE-OMAR",
                    "先留住进修报名和教材预算，多余现金可作分散投资。用本人持仓市值比较行业集中度，按多个可见标的的估值、价差和流动性权衡小额再平衡；等待信息也有机会成本。"));

    static PersonalMarketMandate select(DecisionRun.Call call) {
        if (!RunManifest.BOARD_AUDIENCE_RUN_ID.equals(call.runId()) || !call.allowedTools().contains(LIMIT)) return null;
        JsonNode root;
        try {
            root = JSON.readTree(call.inputText());
        } catch (IOException ignored) {
            return null;
        }
        if (root == null) return null;
        String person = root.path("person").asText("");
        PersonalMarketMandate profile = PROFILES.get(person);
        if (profile == null || !call.actionId().matches("person-decision:" + person + ":[1-9][0-9]*")
                || !root.at("/engineering/exchangeSessions/sessionOpen").isBoolean()
                || !root.at("/engineering/exchangeSessions/sessionOpen").booleanValue()) return null;
        boolean owner = false;
        for (JsonNode row : root.at("/profile/accounts")) {
            if (profile.account.equals(row.path("accountId").textValue())
                    && "PERSONAL".equals(row.path("kind").textValue())) owner = true;
        }
        if (!owner) return null;
        boolean listed = false;
        for (JsonNode tool : root.path("tools")) {
            if (LIMIT.equals(tool.path("name").textValue())) listed = true;
        }
        if (!listed) return null;
        for (JsonNode objective : root.at("/engineering/deliberation/objectives")) {
            if (!("person:" + person).equals(objective.path("id").textValue())
                    || !("household-plans-v1/" + person).equals(objective.at("/personalPlan/sourceId").textValue())) continue;
            for (JsonNode row : objective.at("/personalPlan/ownedAccounts")) {
                if (profile.account.equals(row.path("accountId").textValue())) return profile;
            }
        }
        return null;
    }

    String systemText(String original) {
        return original + "\n" + COMMON + "本人的投资取向：" + preference;
    }

    /** 派发前独占写入真实请求的系统消息。完整身份可联结世界中随后保存的原回执和实际用量。 */
    boolean recordDispatch(Path directory, DecisionRun.Call call, DeepSeekClient.Request request) throws IOException {
        var identity = JSON.createArrayNode().add(call.runId()).add(call.actionId()).add(call.attemptId())
                .add(call.attemptNo()).add(call.recoveryGeneration());
        var row = JSON.createObjectNode();
        row.put("schema", SOURCE);
        row.put("stage", "PREPARED_FOR_HTTP");
        row.put("provider", LiveDecisionProvider.USAGE_SOURCE);
        row.put("runId", call.runId()).put("actionId", call.actionId()).put("attemptId", call.attemptId());
        row.put("attemptNo", call.attemptNo()).put("recoveryGeneration", call.recoveryGeneration());
        row.put("person", person).put("accountId", account).put("objectiveSource", "household-plans-v1/" + person);
        row.put("model", request.model()).put("providerPolicy", request.providerPolicy());
        row.put("inputSha256", sha256(call.inputText().getBytes(StandardCharsets.UTF_8)));
        row.put("systemSha256", sha256(request.systemText().getBytes(StandardCharsets.UTF_8)));
        row.put("systemText", request.systemText());
        Files.createDirectories(directory);
        Path path = directory.resolve(person + "-" + sha256(JSON.writeValueAsBytes(identity)) + ".json");
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = ByteBuffer.wrap(JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(row));
            while (bytes.hasRemaining()) file.write(bytes);
            file.force(true);
        } catch (FileAlreadyExistsException duplicate) {
            return false;
        }
        return true;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
