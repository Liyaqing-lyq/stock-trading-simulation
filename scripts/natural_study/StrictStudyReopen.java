import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.OpeningRegistry;
import edu.cufe.auction.world.WorldJournalScanner;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import edu.cufe.auction.world.WorldRuntime;
import java.util.TreeMap;
import java.util.TreeSet;

/** 用冻结业务实现严格重开已封卷日志的临时副本，不启动调度宿主。 */
public class StrictStudyReopen {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String RUN = "web-ten-company-autonomy-v25";

    static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what);
    }

    static void amount(BigDecimal actual, JsonNode field, String what) {
        require(field != null && (actual == null ? field.isNull()
                : field.isTextual() && actual.compareTo(new BigDecimal(field.asText())) == 0), what);
    }

    static long number(JsonNode row, String field) {
        if (!row.hasNonNull(field)) throw new IllegalArgumentException(field);
        return Long.parseLong(row.get(field).asText());
    }

    record AttemptRef(DecisionModel.Decision decision, DecisionModel.Attempt attempt) {}

    public static void main(String[] args) throws Exception {
        Path journal = Path.of(args[0]), run = Path.of(args[1]);
        var first = WorldJournalScanner.readPrefix(journal,1,null).first();
        require(first != null && RUN.equals(first.runId()), "需要正式十公司 v25 原生日志");
        var openingEvents=first.events().stream().filter(event->"RUN_MANIFEST_V1".equals(event.type())).toList();
        require(openingEvents.size()==1,"首帧没有唯一的持久开局清单");
        var persisted=JSON.readTree(openingEvents.getFirst().payload()).required("manifest");
        require(RUN.equals(persisted.required("runId").asText()),"首帧清单的运行身份不符");
        var persistedVersions=persisted.required("dataVersions");
        JsonNode result = JSON.readTree(run.resolve("result.json").toFile());
        JsonNode admin = result.required("admin"), live = result.required("live"), autonomy = result.required("autonomy");
        ObjectNode proof = JSON.createObjectNode();
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            var snap = world.snapshot();
            require(RUN.equals(world.profile().manifest().runId()), "冻结工厂没有恢复正式 v25");
            var openingPolicies=proof.putObject("openingPolicies");
            var data=world.profile().manifest().dataVersions();
            for (var entry : Map.ofEntries(
                    Map.entry("board-material-audience","eligible-seats-at-registration-v1"),
                    Map.entry("bank-resolution-payments","beneficiary-claims-v1"),
                    Map.entry("document-reading-clock","body-pacing-300-v1"),
                    Map.entry("editorial-template-guide","office-source-map-keys-v1"),
                    Map.entry("issuer-period-metrics","operating-evidence-v1"),
                    Map.entry("editorial-draft-visibility","submitted-document-v1"),
                    Map.entry("crisis-office-objectives","active-appointments-v1"),
                    Map.entry("personal-note-contract","explicit-note-reference-v1"),
                    Map.entry("decision-envelope-guide","typed-review-fields-v1"),
                    Map.entry("interview-action-feedback","bound-coordination-v1"),
                    Map.entry("social-action-feedback","bound-message-v1"),
                    Map.entry("periodic-action-feedback","bound-period-result-v1"),
                    Map.entry("periodic-meeting-view","readable-period-material-v1"),
                    Map.entry("digital-cessation","board-wind-down-v1"),
                    Map.entry("editorial-review-feedback","private-revision-reading-v1"),
                    Map.entry("interview-window-basis","execution-clock-v1"),
                    Map.entry("web-person-takeover","marked-branch-v1"),
                    Map.entry("personal-news-ranking","visible-interest-v1"),
                    Map.entry("news-exploration-slot","4"),
                    Map.entry("market-session-wake","role-exposure-choice-v1"),
                    Map.entry("media-subscriptions","consented-interview-delivery-v1"),
                    Map.entry("cross-border-editing","dual-clock-editing-v1"),
                    Map.entry("pharma-licensing","approved-use-contract-v1"),
                    Map.entry("hydro-inflow-path","finite-1080d-v1"),
                    Map.entry("interview-autonomy","active-session-turn-v1"),
                    Map.entry("issuer-decisions","engineering-cash-dividend-v1"),
                    Map.entry("personal-market-orders","immediate-unfilled-cancel-v1"),
                    Map.entry("customer-personal-tools","personal-communication-v1"),
                    Map.entry("issuer-dividend-amendments","board-correction-before-record-v1"),
                    Map.entry("onsite-decision-clock","observed-action-completion-v1"),
                    Map.entry("personal-discovery-catalog","bounded-catalog-search-pages-v1"),
                    Map.entry("personal-participant-history","bounded-personal-history-v1"),
                    Map.entry("aggregator-evidence","read-published-stories-only-v1"),
                    Map.entry("editorial-source-accounting","registered-origin-groups-v1"),
                    Map.entry("decision-argument-decimals","exact-json-decimal-v1"),
                    Map.entry("role-tool-arguments","conditional-fields-and-readable-errors-v1"),
                    Map.entry("public-post-review-wake","defer-catalog-count-with-post-v1"),
                    Map.entry("crisis-action-arguments","operation-specific-line-identity-v1"),
                    Map.entry("board-research-arguments","action-and-evidence-reference-v1"),
                    Map.entry("interview-time-contract","effective-window-reading-floor-v1"),
                    Map.entry("personal-belief-contract","visible-orders-evidence-v1"),
                    Map.entry("bank-loan-loss","manager-impair-writeoff-v1"),
                    Map.entry("material-information-trading","issuer-disclosure-window-v1"),
                    Map.entry("media-withdrawal","published-version-notice-v1"),
                    Map.entry("media-work-calendar","finite-business-shifts-v1"),
                    Map.entry("dividend-claims","holder-and-issuer-followup-v1"),
                    Map.entry("personal-attention","weekday-duty-windows-v1")).entrySet()) {
                require(entry.getValue().equals(data.get(entry.getKey()))
                        && entry.getValue().equals(persistedVersions.path(entry.getKey()).asText()),
                        "持久首帧或正式工厂开局清单不符 "+entry.getKey());
                openingPolicies.put(entry.getKey(),entry.getValue());
            }
            require(persistedVersions.equals(JSON.valueToTree(data)),"首帧全部版本键与正式工厂不同");
            for (var view : new JsonNode[]{admin,live}) {
                require(RUN.equals(view.required("runId").asText()) && snap.position()==number(view,"position")
                        && snap.timeMillis()==number(view,"timeMillis"), "终帧与实时/管理员记录不同");
            }
            require(number(autonomy,"position")<=snap.position() && number(autonomy,"timeMillis")<=snap.timeMillis(),
                    "调度器停点晚于真实终帧");
            proof.put("runId",RUN).put("position",snap.position()).put("timeMillis",snap.timeMillis())
                    .put("autonomyStopPosition",number(autonomy,"position"));
            var issuers = new TreeMap<String,String>();
            for (OpeningRegistry.Security s : world.openingRegistry().orElseThrow().securities())
                require(issuers.put(s.symbol(),s.issuerOrganizationId())==null,"证券重复");
            require(issuers.size()==10 && new HashSet<>(issuers.values()).size()==10,"十家公司与证券登记不完整");
            proof.set("issuers",JSON.valueToTree(issuers));
            var cashRows = new HashSet<>(snap.accounts().keySet());
            var owners = new TreeSet<String>();
            for (var row : admin.required("accounts")) {
                String accountId = row.required("accountId").asText();
                var actual = snap.accounts().get(accountId);
                require(cashRows.remove(accountId) && actual.ownerId().equals(row.required("ownerId").asText()),
                        "账户或归属不同 "+accountId);
                owners.add(actual.ownerId());
                amount(actual.cash(),row.get("cash"),"逐户余额不同 "+accountId);
            }
            require(cashRows.isEmpty(),"管理员遗漏账户");
            BigDecimal cash = snap.accounts().values().stream().map(a->a.cash()).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal openingCash = world.profile().openings().stream().map(a->a.cash()).reduce(BigDecimal.ZERO, BigDecimal::add);
            require(cash.compareTo(openingCash)==0,"与正式开局总现金不守恒");
            proof.put("accounts",snap.accounts().size()).put("cash",cash.toPlainString()).put("openingCash",openingCash.toPlainString());
            proof.put("adminOwnersWithCashAccountsChecked",owners.size())
                    .put("openingRegisteredPropertyOwners",world.openingRegistry().orElseThrow().owners().size());
            for (var row : admin.required("owners")) {
                String id = row.required("ownerId").asText();
                require(owners.remove(id),"非当期所有人或主体重复 "+id);
                var v = world.valuation(id);
                require(v.position()==snap.position() && v.atMillis()==snap.timeMillis()
                        && v.status().name().equals(row.required("status").asText()),"估值状态或时点不同 "+id);
                amount(v.cash(),row.get("cash"),"主体现金不同 "+id);
                amount(v.holdings(),row.get("holdings"),"主体证券市值不同 "+id);
                amount(v.netWorth(),row.get("netWorth"),"主体净值不同 "+id);
            }
            require(owners.isEmpty(),"管理员遗漏资产主体");
            var registeredStatus = new TreeMap<String,Long>();
            for (var owner : world.openingRegistry().orElseThrow().owners()) {
                var value = world.valuation(owner.ownerId());
                require(value.ownerId().equals(owner.ownerId()) && value.position()==snap.position()
                        && value.atMillis()==snap.timeMillis(),"产权登记主体估值截止不同 "+owner.ownerId());
                registeredStatus.merge(value.status().name(),1L,Long::sum);
            }
            proof.set("registeredOwnerValuationStatuses",JSON.valueToTree(registeredStatus));
            var shares = new TreeMap<String,Long>();
            for (var lot : snap.securities().orElseThrow().lots()) shares.merge(lot.symbol(),lot.remaining(),Math::addExact);
            for (var s : world.openingRegistry().orElseThrow().securities())
                require(shares.getOrDefault(s.symbol(),0L)==world.issuedSharesAt(s.symbol(),snap.position()),"当期已发行总股份不同 "+s.symbol());
            proof.set("shares", JSON.valueToTree(shares));
            var pending = new HashMap<String,edu.cufe.auction.world.PendingTask>();
            for (var task : snap.pending()) pending.put(task.taskId(),task);
            require(pending.size()==number(admin,"pendingCount"),"未到期任务数不同");
            for (var row : admin.required("pending")) {
                var task = pending.remove(row.required("taskId").asText());
                require(task!=null && task.kind().equals(row.required("kind").asText()) && task.phase().name().equals(row.required("phase").asText())
                        && task.dueTimeMillis()==number(row,"dueTimeMillis"),"待办身份或到期时间不同");
            }
            require(pending.isEmpty(),"待办名单不完整");
            proof.put("pending",snap.pending().size()).put("orders",snap.exchange().orElseThrow().orders().size());
            var trades = snap.exchange().orElseThrow().trades();
            var reported = admin.required("trades");
            require(trades.size()==reported.size(),"成交数不同");
            for (int i=0;i<trades.size();i++) {
                var trade=trades.get(i);
                var row=reported.get(i);
                require(trade.tradeId()==number(row,"tradeId") && trade.quantity()==number(row,"quantity")
                        && trade.timeMillis()==number(row,"timeMillis") && trade.symbol().equals(row.required("symbol").asText())
                        && trade.buyAccountId().equals(row.required("buyAccountId").asText())
                        && trade.sellAccountId().equals(row.required("sellAccountId").asText()),"逐笔成交记录不同");
                amount(trade.price(),row.get("price"),"成交价不同");
            }
            proof.put("trades",trades.size());
            var decisions = snap.decisions().orElseThrow();
            var attempts = new HashMap<String,AttemptRef>();
            for (var d : decisions.state().decisions()) for (var a : d.attempts())
                require(attempts.put(a.attemptId(),new AttemptRef(d,a))==null,"重复尝试编号");
            var segment = new HashSet<String>();
            List<WorldRuntime.DecisionAudit> rejectedLate = null;
            for (int i=1; i<=number(result,"httpCalls"); i++) {
                JsonNode call=JSON.readTree(run.resolve("call-"+i+".json").toFile());
                JsonNode completion=JSON.readTree(run.resolve("reply-"+i+".json").toFile());
                JsonNode reply=completion.required("reply"), provenance=JSON.readTree(run.resolve("provider-"+i+".json").toFile());
                String attemptId=call.required("attemptId").asText();
                var ref=attempts.get(attemptId);
                require(ref!=null && segment.add(attemptId),"外发未匹配唯一真实尝试 "+attemptId);
                var a=ref.attempt(); var d=ref.decision();
                for (var raw : new JsonNode[]{call,reply,provenance}) {
                    require(RUN.equals(raw.required("runId").asText()) && d.actionId().equals(raw.required("actionId").asText())
                            && a.attemptId().equals(raw.required("attemptId").asText()) && a.attemptNo()==number(raw,"attemptNo")
                            && a.recoveryGeneration()==number(raw,"recoveryGeneration"),"尝试身份不同 "+attemptId);
                }
                require(d.inputText().equals(call.required("inputText").asText()) && decisions.dispatch(attemptId)!=null,
                        "输入或外发授权不同 "+attemptId);
                String body=reply.required("body").asText();
                var declared = JSON.treeToValue(reply.required("usage"),DecisionModel.Usage.class);
                String source=reply.required("usageSource").asText();
                boolean recorded=a.replyReceived() && a.replyBody().equals(body)
                        && Objects.equals(a.declaredUsage(),declared) && a.usageSource().equals(source);
                if (!recorded) recorded=decisions.archives().stream().anyMatch(x->x.actionId().equals(d.actionId())
                        && x.attemptId().equals(attemptId) && x.attemptNo()==a.attemptNo() && x.generation()==a.recoveryGeneration()
                        && x.body().equals(body) && Objects.equals(x.usage(),declared) && x.usageSource().equals(source));
                if (!recorded) {
                    if (rejectedLate==null) rejectedLate=world.decisionAudits().stream()
                            .filter(x->x.kind().equals("REJECTED_IDENTITY_REUSE")).toList();
                    String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
                    recorded=rejectedLate.stream().anyMatch(x->x.actionId().equals(d.actionId()) && x.attemptId().equals(attemptId)
                            && x.attemptNo()==a.attemptNo() && x.recoveryGeneration()==a.recoveryGeneration()
                            && x.bodySha256().equals(sha) && Objects.equals(x.declaredUsage(),declared)
                            && x.usageSource().equals(source));
                }
                require(recorded,"回执正文或用量与原生尝试及归档不同 "+attemptId);
            }
            proof.put("decisions",decisions.state().decisions().size()).put("attempts",attempts.size())
                    .put("segmentProviderAttempts",segment.size()).put("archivedReplies",decisions.archives().size());
        }
        System.out.println(JSON.writeValueAsString(proof));
    }
}
