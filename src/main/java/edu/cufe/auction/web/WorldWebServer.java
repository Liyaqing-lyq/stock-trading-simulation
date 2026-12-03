package edu.cufe.auction.web;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import edu.cufe.auction.world.RoleTradingView;
import edu.cufe.auction.world.BranchOrigin;
import edu.cufe.auction.world.BranchRejectedException;
import edu.cufe.auction.world.RoleView;
import edu.cufe.auction.world.ValuationModel;
import edu.cufe.auction.world.WorldRuntime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 本机回环 Web 传输层：只绑定 127.0.0.1，会话/同源/方法/内容类型/大小全部在此校验。
 *
 * <p>JSON 入口是严格的：拒绝重复键、尾随内容、null/非对象、未知字段；数字时间与位置只接受
 * 规范十进制字符串或严格 JSON 整数，浮点与溢出直接 400；{@code confirm} 必须是布尔 true。</p>
 *
 * <p>本类不持有任何世界状态；所有世界读写都投递给 {@link WorldWebHost} 的 writer 线程。</p>
 */
public final class WorldWebServer implements AutoCloseable {

    /** 单请求体上限 16 KiB。 */
    public static final int MAX_BODY_BYTES = 16 * 1024;

    private static final String LEGACY_COOKIE = "world_session";
    private static final String REQUEST_MARKER = "X-World-Request";
    private static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; frame-ancestors 'none'";
    private static final Set<String> LOGIN_FIELDS = Set.of("bootstrap");
    private static final Set<String> PERSON_FIELDS = Set.of("personId");
    /** 管理端详情页：只读 GET，一个页面一个请求。 */
    private static final Set<String> DETAIL_PATHS = Set.of("/api/admin/company",
            "/api/admin/people", "/api/admin/information", "/api/admin/performance", "/api/admin/course",
            "/api/admin/course/orders", "/api/admin/course/trades", "/api/admin/course/receipts");
    /** 市场历史请求字段：只有证券与周期。 */
    private static final Set<String> MARKET_HISTORY_FIELDS = Set.of("symbol", "period");
    /** 表现历史请求字段：主体与所选区间的起止确认位置。 */
    private static final Set<String> PERFORMANCE_HISTORY_FIELDS = Set.of("ownerId", "startPosition",
            "endPosition");
    private static final Set<String> LIVE_START_FIELDS = Set.of("expectedPosition", "expectedRevision",
            "persons", "scene", "companyId");
    private static final Set<String> LIVE_CONTROL_FIELDS = Set.of("expectedPosition");
    private static final Set<String> LIVE_ACTIONS = Set.of("/api/admin/live/start", "/api/admin/live/stop",
            "/api/admin/live/pause", "/api/admin/live/resume");
    private static final Set<String> ADVANCE_FIELDS = Set.of("expectedPosition", "targetMillis");
    private static final Set<String> REVEAL_FIELDS = Set.of("confirm");
    private static final Set<String> ROUTE_REPLACE_FIELDS = Set.of("expectedRevision", "routes");
    /** 历史索引查询参数：只允许起点与条数。 */
    private static final Set<String> HISTORY_INDEX_QUERY = Set.of("after", "limit");
    /** 历史视图查询参数：只允许位置。 */
    private static final Set<String> HISTORY_VIEW_QUERY = Set.of("position");
    /** 检查点核验请求体上限：信封含整份状态，比普通命令体大，但仍严格有界。 */
    public static final int MAX_CHECKPOINT_BYTES = 4 * 1024 * 1024;
    /** 历史端点路径（只读，仅管理员）。 */
    private static final String HISTORY_INDEX_PATH = "/api/admin/history";
    private static final String HISTORY_VIEW_PATH = "/api/admin/history/view";
    private static final String HISTORY_CHECKPOINT_PATH = "/api/admin/history/checkpoint";
    private static final String HISTORY_VERIFY_PATH = "/api/admin/history/verify";
    /** 分支运行管理端点：列表 / 创建 / 启动 / 停止 / 进入。 */
    private static final String BRANCHES_PATH = "/api/admin/branches";
    private static final String RUNS_PATH = "/api/admin/runs";
    private static final Set<String> BRANCH_QUERY = Set.of("position");
    private static final Set<String> BRANCH_CREATE_FIELDS = Set.of("position", "childRunId", "kind",
            "note");
    private static final Set<String> HANDOFF_FIELDS = Set.of("token", "probe", "personId");
    private static final Set<String> ROUTE_FIELDS = Set.of("scene", "slotId", "model", "enabled",
            "maxCalls", "maxTotalTokens", "maxOutputTokens", "maxConcurrency", "budgetPolicy", "providerPolicy");
    /** 工程页公司选择：只接受一个公司标识。 */
    private static final Set<String> ENGINEERING_COMPANY_FIELDS = Set.of("companyId");
    /** 工程命令：字段全部显式列出，未知字段直接 400。 */
    private static final Set<String> ENGINEERING_ACTION_FIELDS = Set.of("expectedPosition",
            "commandId", "taskId", "dueTimeMillis", "companyId", "tool", "contractId", "workId",
            "trancheIndex", "units", "amount", "purpose", "authorizationRef", "meetingId",
            "materialId", "docId", "docVersion", "vote", "recused", "appointmentId",
            "appointPersonId", "appointRole", "appointAction", "effectiveAt", "endsAt",
            "waiverId", "customerPartyId", "laborLimit", "procurementLimit", "period",
            "materialDeadline", "opensAt", "closesAt", "durationMillis", "draftId",
            "draftVersion", "publisherPersonId", "expiresAt", "authorizationId", "note",
            "metrics");
    /** 阅读命令：阅读者只由会话决定，body 不接收人物字段。 */
    private static final Set<String> READ_FIELDS = Set.of("expectedPosition", "commandId",
            "taskId", "dueTimeMillis", "docId", "version");
    /** 群组动作：人物只由会话决定，body 不接收人物字段。 */
    private static final Set<String> GROUP_FIELDS = Set.of("expectedPosition", "commandId",
            "taskId", "dueTimeMillis", "action", "groupId", "inviteePartyId", "inviteId",
            "accept", "docId", "basedOnVersion", "title", "body", "cites");
    /** 银行人物动作：业务字段全部显式，身份/主体由会话与真实任职决定。 */
    private static final Set<String> BANK_ACTION_FIELDS = Set.of("commandId", "taskId", "kind",
            "organizationPartyId", "amount", "rateU", "tenorMs", "purpose", "sourceToken",
            "payeeToken", "loanId", "workMillis");
    /** 金额只接受最多两位小数的规范十进制。 */
    private static final java.util.regex.Pattern MONEY_TEXT =
            java.util.regex.Pattern.compile("-?(0|[1-9][0-9]{0,14})(\\.[0-9]{1,2})?");

    /** 严格读取器：重复键、尾随内容、浮点精度全部不放过。 */
    private static final ObjectMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final WorldWebHost host;
    private final KeySlots keys;
    private final SceneRoutes routes;
    private final int requestedPort;
    private final Path staticDir;
    private final Consumer<String> consoleSink;
    private final SecureRandom random = new SecureRandom();
    private final AtomicReference<String> bootstrap;
    private final WebSessions sessions = new WebSessions();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService executor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "world-web-http");
        thread.setDaemon(true);
        return thread;
    });
    private HttpServer server;
    private int port = -1;
    /** 本实例的会话 cookie 名：分支子运行用 {@code world_session_<runId>}，普通运行沿用旧名。 */
    private final String cookieName;
    /** 分支子进程的一次性 handoff 凭据；只有子进程非空，父进程为 null（该端点 404）。 */
    private final String handoffToken;
    private RunLauncher launcher;
    private JsonNode experimentReport;
    private boolean localAccess;

    /**
     * 构造（尚未监听），静态资源取自 classpath /web/。
     *
     * @param host      唯一 writer 宿主
     * @param keys      凭据槽位
     * @param routes    五场景路由配置
     * @param port      端口；0 表示由系统分配
     * @param bootstrap 本机管理员一次性引导凭据（不写日志、不进 DTO）
     */
    public WorldWebServer(WorldWebHost host, KeySlots keys, SceneRoutes routes, int port,
                          String bootstrap) {
        this(host, keys, routes, port, bootstrap, null, System.out::println);
    }

    /**
     * 构造（尚未监听）。
     *
     * @param host        唯一 writer 宿主
     * @param keys        凭据槽位
     * @param routes      五场景路由配置
     * @param port        端口；0 表示由系统分配
     * @param bootstrap   本机管理员一次性引导凭据（不写日志、不进 DTO）
     * @param staticDir   静态资源目录；null 表示从 classpath /web/ 读取
     * @param consoleSink 本机控制台输出（用于轮换后的新引导凭据）
     */
    public WorldWebServer(WorldWebHost host, KeySlots keys, SceneRoutes routes, int port,
                          String bootstrap, Path staticDir, Consumer<String> consoleSink) {
        this(host, keys, routes, port, bootstrap, staticDir, consoleSink, null, null);
    }

    /**
     * 构造（尚未监听）；分支子运行用这一层指定“按运行分名”的 cookie 与 handoff 凭据。
     *
     * @param host         唯一 writer 宿主
     * @param keys         凭据槽位
     * @param routes       五场景路由配置
     * @param port         端口；0 表示由系统分配
     * @param bootstrap    本机管理员一次性引导凭据（不写日志、不进 DTO）
     * @param staticDir    静态资源目录；null 表示从 classpath /web/ 读取
     * @param consoleSink  本机控制台输出（用于轮换后的新引导凭据）
     * @param runId        本实例运行的标识；非空时 cookie 名为 {@code world_session_<runId>}
     * @param handoffToken 父进程交给本子进程的 handoff 凭据；null 表示本进程不接受换发
     */
    public WorldWebServer(WorldWebHost host, KeySlots keys, SceneRoutes routes, int port,
                          String bootstrap, Path staticDir, Consumer<String> consoleSink,
                          String runId, String handoffToken) {
        if (host == null || keys == null || routes == null) {
            throw new IllegalArgumentException("Web 服务参数不合法");
        }
        if (bootstrap == null || bootstrap.isBlank()) {
            throw new IllegalArgumentException("引导凭据不能为空");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("端口不合法");
        }
        this.host = host;
        this.keys = keys;
        this.routes = routes;
        this.requestedPort = port;
        this.staticDir = staticDir;
        this.consoleSink = consoleSink == null ? System.out::println : consoleSink;
        this.bootstrap = new AtomicReference<>(bootstrap);
        this.cookieName = cookieNameFor(runId);
        this.handoffToken = handoffToken == null || handoffToken.isBlank() ? null : handoffToken;
    }

    /**
     * 本实例使用的会话 cookie 名。
     *
     * <p>cookie 按 host 作用域、<b>忽略端口</b>：同一台机器上的父运行与子运行如果共用
     * {@code world_session}，登录会互相覆盖。因此每条运行一个名字；普通运行仍用旧名，
     * 既有服务与旧测试行为不变。</p>
     *
     * @param runId 运行标识；空表示普通运行
     * @return cookie 名
     */
    public static String cookieNameFor(String runId) {
        return runId == null || runId.isBlank() ? LEGACY_COOKIE : LEGACY_COOKIE + "_" + runId;
    }

    /**
     * 挂上本机分支运行管理器（必须在 {@link #start()} 之前调用）。
     *
     * @param launcher 启动器；null 表示本进程不提供运行管理端点
     */
    public void attachLauncher(RunLauncher launcher) {
        this.launcher = launcher;
    }

    /** 挂载同档的已核验实验报告，仅上帝组织页可读；必须在监听前调用。 */
    public void attachExperimentReport(JsonNode report) {
        if (server != null) throw new IllegalStateException("报告必须在启动前挂载");
        if (report == null || !report.isObject()
                || !"world-cycle-run-v1".equals(report.path("schema").asText())
                || !report.path("runId").asText().equals(host.runId())
                || !report.path("days").isArray() || report.path("days").size() > 365
                || !report.path("companies").isArray())
            throw new IllegalArgumentException("实验报告格式或所属运行不符");
        experimentReport = report.deepCopy();
    }

    /** 本机所有者直达模式；必须在监听前显式启用，保留同源校验、会话与人物权限。 */
    public void enableLocalAccess() {
        if (server != null) throw new IllegalStateException("本机访问模式必须在启动前设置");
        localAccess=true;
    }

    /**
     * 开始监听 127.0.0.1。
     *
     * @throws IOException 绑定失败
     */
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(
                InetAddress.getByName("127.0.0.1"), requestedPort), 0);
        server.createContext("/", this::handle);
        server.setExecutor(executor);
        server.start();
        port = server.getAddress().getPort();
    }

    /** @return 实际监听端口 */
    public int port() {
        return port;
    }

    /** @return 本机基地址（不含路径） */
    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    /** 停止监听；不关闭宿主。 */
    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        executor.shutdownNow();
    }

    // ---------------------------------------------------------------- 路由

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            if (!"GET".equals(method) && !"POST".equals(method)) {
                send(exchange, 405, error("METHOD_NOT_ALLOWED", "只支持 GET 与 POST"));
                return;
            }
            String hostHeader = exchange.getRequestHeaders().getFirst("Host");
            if (!hostAllowed(hostHeader)) {
                send(exchange, 403, error("HOST_NOT_ALLOWED", "只接受本机地址访问"));
                return;
            }
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null && !origin.equals("http://" + hostHeader)) {
                send(exchange, 403, error("ORIGIN_NOT_ALLOWED", "跨源请求被拒绝"));
                return;
            }
            if ("POST".equals(method)) {
                if (origin == null
                        || !"1".equals(exchange.getRequestHeaders().getFirst(REQUEST_MARKER))) {
                    send(exchange, 403, error("REQUEST_MARKER_REQUIRED", "缺少本机请求标记"));
                    return;
                }
            }
            String path = exchange.getRequestURI().getPath();
            if ("GET".equals(method) && serveStatic(exchange, path)) {
                return;
            }
            if ("/api/session/local".equals(path) && "POST".equals(method) && localAccess) {
                jsonBody(exchange, Set.of());
                if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress()
                        || "cross-site".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Site"))
                        || exchange.getRequestHeaders().containsKey("Forwarded")
                        || exchange.getRequestHeaders().containsKey("X-Forwarded-For")) {
                    send(exchange,403,error("LOCAL_ONLY","本机直达只接受本机同源访问"));return;
                }
                var existing=resolveSession(exchange);
                if (existing.isEmpty() || existing.get().role()!=WebSessions.Role.ADMIN)
                    setCookie(exchange,sessions.create(WebSessions.Role.ADMIN,null));
                send(exchange,200,"{\"role\":\"ADMIN\",\"localAccess\":true}");return;
            }
            if ("/api/session".equals(path) && "POST".equals(method)) {
                login(exchange);
                return;
            }
            if ("/api/session/handoff".equals(path) && "POST".equals(method)
                    && handoffToken != null) {
                handoff(exchange);
                return;
            }
            if (!knownRoute(path, method)) {
                send(exchange, 404, error("NOT_FOUND", "没有这个接口"));
                return;
            }
            Optional<WebSessions.Session> session = resolveSession(exchange);
            if (session.isEmpty()) {
                send(exchange, 401, error("UNAUTHENTICATED", "会话不存在或已失效，请重新登录"));
                return;
            }
            if ("/api/admin/person-takeover".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> personTakeover(exchange, session.get()));
                return;
            }
            if ("/api/me/takeover".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> personTakeover(exchange, session.get()));
                return;
            }
            if ("/api/session".equals(path) && "GET".equals(method)) {
                currentSession(exchange, session.get());
                return;
            }
            if ("/api/session/logout".equals(path) && "POST".equals(method)) {
                logout(exchange, session.get());
                return;
            }
            if ("/api/session/person".equals(path) && "POST".equals(method)) {
                switchPerson(exchange, session.get());
                return;
            }
            if ("/api/admin/world-exposure".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange,session.get(),()-> {
                    JsonNode view;
                    try { view=mapper.valueToTree(host.worldExposure()); }
                    catch (WorldWebHost.BusyException busy) { throw busy; }
                    catch (Exception failure) { throw new WorldIoFailure(); }
                    send(exchange,200,mapper.writeValueAsString(view));
                });return;
            }
            if ("/api/admin/world".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange,session.get(),()-> {
                    JsonNode view;
                    try { view=mapper.valueToTree(host.worldOverview()); }
                    catch (WorldWebHost.BusyException busy) { throw busy; }
                    catch (Exception failure) { throw new WorldIoFailure(); }
                    if(experimentReport!=null)((com.fasterxml.jackson.databind.node.ObjectNode)view).set("experiment",experimentReport);
                    send(exchange,200,mapper.writeValueAsString(view));
                });return;
            }
            if ("/api/admin/view".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> adminView(exchange));
                return;
            }
            if ("/api/admin/period-statement".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> periodStatement(exchange));
                return;
            }
            if (DETAIL_PATHS.contains(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> adminDetails(exchange, path));
                return;
            }
            if ("/api/admin/recall".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> recallView(exchange));
                return;
            }
            if (("/api/admin/media".equals(path) || "/api/admin/capabilities".equals(path)
                    || "/api/admin/interview".equals(path)
                    || "/api/admin/dialogue".equals(path)
                    || "/api/admin/evidence".equals(path)
                    || "/api/admin/social".equals(path))
                    && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> mediaOverview(exchange, path));
                return;
            }
            if ("/api/admin/media-story".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> mediaStory(exchange));
                return;
            }
            if ("/api/admin/market-history".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> marketHistory(exchange));
                return;
            }
            if ("/api/admin/performance-history".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> performanceHistory(exchange));
                return;
            }
            if ("/api/admin/beliefs".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> beliefView(exchange));
                return;
            }
            if (HISTORY_INDEX_PATH.equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> historyIndex(exchange));
                return;
            }
            if (HISTORY_VIEW_PATH.equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> historyView(exchange));
                return;
            }
            if (HISTORY_CHECKPOINT_PATH.equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> historyCheckpoint(exchange));
                return;
            }
            if (HISTORY_VERIFY_PATH.equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> historyVerify(exchange));
                return;
            }
            if (BRANCHES_PATH.equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> branchList(exchange));
                return;
            }
            if (BRANCHES_PATH.equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> createBranch(exchange));
                return;
            }
            if (RUNS_PATH.equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> runsView(exchange));
                return;
            }
            if (runActionPath(path) != null) {
                requireAdmin(exchange, session.get(), () -> runAction(exchange, path));
                return;
            }
            if ("/api/admin/keys".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> listKeys(exchange));
                return;
            }
            if ("/api/admin/routes".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> readRoutes(exchange));
                return;
            }
            if ("/api/admin/routes".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> replaceRoutes(exchange));
                return;
            }
            if ("/api/admin/live".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> send(exchange, 200,
                        mapper.writeValueAsString(liveState())));
                return;
            }
            if ("/api/admin/autonomy".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requireAdmin(exchange, session.get(), () -> autonomyAction(exchange, method));
                return;
            }
            if ("/api/admin/founder-mandates".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requireAdmin(exchange, session.get(), () -> founderMandates(exchange, method));
                return;
            }
            if ("/api/admin/property-identities".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> propertyIdentity(exchange, null));
                return;
            }
            if ("/api/admin/ops-labor-mandates".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requireAdmin(exchange, session.get(), () -> opsLaborMandates(exchange, method));
                return;
            }
            if (LIVE_ACTIONS.contains(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> liveAction(exchange, path));
                return;
            }
            if ("/api/admin/advance".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> advance(exchange));
                return;
            }
            if (path.startsWith("/api/admin/keys/") && path.endsWith("/reveal")
                    && "POST".equals(method)) {
                String slotId = path.substring("/api/admin/keys/".length(),
                        path.length() - "/reveal".length());
                requireAdmin(exchange, session.get(), () -> reveal(exchange, slotId));
                return;
            }
            if ("/api/me/library".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> personalLibrary(exchange, session.get()));
                return;
            }
            if ("/api/me/portfolio-history".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> {
                    String query = exchange.getRequestURI().getRawQuery();
                    if (query == null || !query.matches("digest=[0-9a-f]{64}")) {
                        send(exchange, 400, error("INVALID", "需要一份本人观察的摘要"));
                        return;
                    }
                    try {
                        var result = host.portfolioHistory(session.get().personId(), query.substring(7));
                        send(exchange, 200, mapper.writeValueAsString(result));
                    } catch (IllegalArgumentException absent) {
                        send(exchange, 404, error("NOT_FOUND", "没有这份个人观察"));
                    } catch (WorldWebHost.BusyException busy) { throw busy; }
                    catch (Exception failure) { throw new WorldIoFailure(); }
                });
                return;
            }
            if ("/api/me/view".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requirePerson(exchange, session.get(), () -> personView(exchange, session.get()));
                return;
            }
            if ("/api/admin/manufacturing".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> manufacturingView(exchange, null));
                return;
            }
            if ("/api/me/manufacturing".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> manufacturingView(exchange, session.get().personId()));
                return;
            }
            if ("/api/me/manufacturing/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> manufacturingAction(exchange, session.get()));
                return;
            }
            if ("/api/admin/operations/loan-promotion".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requireAdmin(exchange, session.get(), () -> disclosedLoan(exchange, "POST".equals(method)));
                return;
            }
            if ("/api/admin/operations/intake".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> manufacturingIntake(exchange));
                return;
            }
            if ("/api/admin/operations/manufacturing-upgrade".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> manufacturingUpgrade(exchange));
                return;
            }
            if ("/api/admin/person-decision-pause".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> personDecisionPause(exchange));
                return;
            }
            if ("/api/admin/operations".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> operationsView(exchange, null));
                return;
            }
            if ("/api/me/operations".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> operationsView(exchange, session.get().personId()));
                return;
            }
            if ("/api/me/resources/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> resourceAction(exchange, session.get()));
                return;
            }
            if ("/api/me/hydro/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> hydroAction(exchange, session.get()));
                return;
            }
            if ("/api/me/digital/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> digitalAction(exchange, session.get()));
                return;
            }
            if ("/api/me/aged/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> agedAction(exchange, session.get()));
                return;
            }
            if ("/api/me/operations/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> operationsAction(exchange, session.get()));
                return;
            }
            if ("/api/admin/research".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> researchView(exchange, null));
                return;
            }
            if ("/api/me/research".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> researchView(exchange, session.get().personId()));
                return;
            }
            if ("/api/me/research/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> researchAction(exchange, session.get()));
                return;
            }
            if ("/api/admin/engineering".equals(path) && "POST".equals(method)) {
                requireAdmin(exchange, session.get(), () -> engineeringAdmin(exchange));
                return;
            }
            if ("/api/me/engineering".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> engineeringMe(exchange, session.get()));
                return;
            }
            if ("/api/me/issuer-dividend".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> issuerDividend(exchange, session.get()));
                return;
            }
            if ("/api/me/engineering/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> engineeringAction(exchange, session.get()));
                return;
            }
            if ("/api/me/read".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> readAction(exchange, session.get()));
                return;
            }
            if ("/api/me/interview".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> interviewMe(exchange, session.get()));
                return;
            }
            if ("/api/me/interview/site-visit".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> siteVisitAction(exchange, session.get()));
                return;
            }
            if ("/api/me/interview/coordination".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> interviewCoordination(exchange, session.get()));
                return;
            }
            if ("/api/me/newsletters".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requirePerson(exchange, session.get(), () -> newsletters(exchange, session.get()));
                return;
            }
            if ("/api/me/media/withdraw".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> withdrawPublishedStory(exchange, session.get()));
                return;
            }
            if ("/api/me/property-identity".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requirePerson(exchange, session.get(), () -> propertyIdentity(exchange, session.get()));
                return;
            }
            if ("/api/me/orders".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requirePerson(exchange, session.get(), () -> personalOrders(exchange, session.get()));
                return;
            }
            if ("/api/me/labor".equals(path) && ("GET".equals(method) || "POST".equals(method))) {
                requirePerson(exchange, session.get(), () -> namedLabor(exchange, session.get()));
                return;
            }
            if ("/api/me/fund-units".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(), () -> fundUnitsAction(exchange, session.get()));
                return;
            }
            if ("/api/me/dialogue".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> dialogueMe(exchange, session.get()));
                return;
            }
            if ("/api/me/evidence".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> evidenceMe(exchange, session.get()));
                return;
            }
            if ("/api/me/social".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> socialMe(exchange, session.get()));
                return;
            }
            if ("/api/me/groups".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> groupsMe(exchange, session.get()));
                return;
            }
            if ("/api/me/groups/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(),
                        () -> groupAction(exchange, session.get()));
                return;
            }
            if ("/api/admin/groups".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> groupsAudit(exchange));
                return;
            }
            if ("/api/admin/bank".equals(path) && "GET".equals(method)) {
                requireAdmin(exchange, session.get(), () -> bankAudit(exchange));
                return;
            }
            if ("/api/me/bank".equals(path) && "GET".equals(method)) {
                requirePerson(exchange, session.get(), () -> bankMe(exchange, session.get()));
                return;
            }
            if ("/api/me/bank/action".equals(path) && "POST".equals(method)) {
                requirePerson(exchange, session.get(),
                        () -> bankAction(exchange, session.get()));
                return;
            }
            send(exchange, 404, error("NOT_FOUND", "没有这个接口"));
        } catch (StopHandling stop) {
            return;
        } catch (WorldIoFailure worldIo) {
            send(exchange, 503, error("WORLD_IO", "本地账本读取失败，请稍后重试"));
        } catch (WorldWebHost.BusyException busy) {
            send(exchange, 503, error("BUSY", "本地写入队列已满，请稍后重试"));
        } catch (IOException failure) {
            send(exchange, 503, error("WORLD_IO", "本地账本读取失败，请稍后重试"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "请求参数不合法"));
        } catch (RuntimeException failure) {
            send(exchange, 500, error("INTERNAL", "服务内部错误"));
        } finally {
            exchange.close();
        }
    }

    private boolean hostAllowed(String hostHeader) {
        if (hostHeader == null || port <= 0) {
            return false;
        }
        String lower = hostHeader.toLowerCase(Locale.ROOT);
        return lower.equals("127.0.0.1:" + port) || lower.equals("localhost:" + port);
    }

    private boolean knownRoute(String path, String method) {
        if (("/api/admin/person-takeover".equals(path) || "/api/me/takeover".equals(path)) && "POST".equals(method)) return true;
        if ("/api/admin/period-statement".equals(path) && "POST".equals(method)) return true;
        if (("/api/admin/world".equals(path) || "/api/admin/world-exposure".equals(path)) && "GET".equals(method)) return true;
        if (("/api/admin/media".equals(path) || "/api/admin/capabilities".equals(path))
                && "GET".equals(method)) return true;
        if ("/api/admin/media-story".equals(path) && "POST".equals(method)) return true;
        if ("/api/session".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/session/logout".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/session/person".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/me/interview".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/me/interview/site-visit".equals(path) && "POST".equals(method)) return true;
        if ("/api/me/interview/coordination".equals(path) && "POST".equals(method)) return true;
        if ("/api/me/newsletters".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/me/media/withdraw".equals(path) && "POST".equals(method)) return true;
        if ("/api/me/orders".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/me/property-identity".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/admin/property-identities".equals(path) && "GET".equals(method)) return true;
        if ("/api/me/labor".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/me/fund-units".equals(path) && "POST".equals(method)) return true;
        if ("/api/me/dialogue".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/me/evidence".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/me/social".equals(path) && "GET".equals(method)) {
            return true;
        }
        if (("/api/me/groups".equals(path) && "GET".equals(method))
                || ("/api/me/groups/action".equals(path) && "POST".equals(method))
                || ("/api/admin/groups".equals(path) && "GET".equals(method))) {
            return true;
        }
        if (("/api/admin/bank".equals(path) && "GET".equals(method))
                || ("/api/me/bank".equals(path) && "GET".equals(method))) {
            return true;
        }
        if ("/api/me/bank/action".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/admin/social".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/evidence".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/interview".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/dialogue".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/view".equals(path) && "GET".equals(method)) {
            return true;
        }
        if (DETAIL_PATHS.contains(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/recall".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/admin/market-history".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/admin/performance-history".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ("/api/admin/beliefs".equals(path) && "POST".equals(method)) {
            return true;
        }
        if ((HISTORY_INDEX_PATH.equals(path) || HISTORY_VIEW_PATH.equals(path)
                || HISTORY_CHECKPOINT_PATH.equals(path)) && "GET".equals(method)) {
            return true;
        }
        if (HISTORY_VERIFY_PATH.equals(path) && "POST".equals(method)) {
            return true;
        }
        if ((BRANCHES_PATH.equals(path) && ("GET".equals(method) || "POST".equals(method)))
                || (RUNS_PATH.equals(path) && "GET".equals(method))
                || runActionPath(path) != null) {
            return true;
        }
        if ("/api/admin/keys".equals(path) && "GET".equals(method)) {
            return true;
        }
        if ("/api/admin/routes".equals(path)
                && ("GET".equals(method) || "POST".equals(method))) {
            return true;
        }
        if (("/api/admin/live".equals(path) && "GET".equals(method))
                || (LIVE_ACTIONS.contains(path) && "POST".equals(method))) {
            return true;
        }
        if ("/api/admin/autonomy".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/admin/founder-mandates".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/admin/ops-labor-mandates".equals(path) && ("GET".equals(method) || "POST".equals(method))) return true;
        if ("/api/admin/advance".equals(path) && "POST".equals(method)) {
            return true;
        }
        if (path.startsWith("/api/admin/keys/") && path.endsWith("/reveal")
                && "POST".equals(method)) {
            return true;
        }
        if ((("/api/admin/manufacturing".equals(path) || "/api/me/manufacturing".equals(path))
                && "GET".equals(method))
                || ("/api/me/manufacturing/action".equals(path) && "POST".equals(method))) return true;
        if ((("/api/admin/operations".equals(path) || "/api/me/operations".equals(path))
                && "GET".equals(method))
                || ("/api/me/operations/action".equals(path) && "POST".equals(method))
                || ("/api/admin/operations/intake".equals(path) && "POST".equals(method))
                || ("/api/admin/operations/manufacturing-upgrade".equals(path) && "POST".equals(method))
                || ("/api/admin/person-decision-pause".equals(path) && "POST".equals(method))
                || ("/api/admin/operations/loan-promotion".equals(path) && ("POST".equals(method) || "GET".equals(method)))
                || ("/api/me/resources/action".equals(path) && "POST".equals(method))
                || ("/api/me/digital/action".equals(path) && "POST".equals(method))
                || ("/api/me/aged/action".equals(path) && "POST".equals(method))
                || ("/api/me/hydro/action".equals(path) && "POST".equals(method))) return true;
        if ((("/api/admin/research".equals(path) || "/api/me/research".equals(path))
                && "GET".equals(method))
                || ("/api/me/research/action".equals(path) && "POST".equals(method))) {
            return true;
        }

        if ("/api/admin/engineering".equals(path) && "POST".equals(method)) {
            return true;
        }
        if (("/api/me/engineering".equals(path) && "GET".equals(method))
                || ("/api/me/engineering/action".equals(path) && "POST".equals(method))
                || ("/api/me/issuer-dividend".equals(path) && "POST".equals(method))
                || ("/api/me/read".equals(path) && "POST".equals(method))) {
            return true;
        }
        return "/api/me/view".equals(path) && ("GET".equals(method) || "POST".equals(method))
                || ("/api/me/library".equals(path) || "/api/me/portfolio-history".equals(path)) && "GET".equals(method);
    }

    private Optional<WebSessions.Session> resolveSession(HttpExchange exchange) {
        List<String> headers = exchange.getRequestHeaders().get("Cookie");
        if (headers == null || headers.isEmpty()) {
            return Optional.empty();
        }
        String token = null;
        for (String header : headers) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (!trimmed.startsWith(cookieName + "=")) {
                    continue;
                }
                String value = trimmed.substring(cookieName.length() + 1);
                if (token != null) {
                    return Optional.empty();
                }
                token = value;
            }
        }
        if (token == null || token.length() < 32) {
            return Optional.empty();
        }
        return sessions.resolve(token);
    }

    private interface BlockingAction {
        void run() throws IOException, WorldWebHost.BusyException, WorldWebHost.PositionMismatch;
    }

    private void requireAdmin(HttpExchange exchange, WebSessions.Session session,
                              BlockingAction action) throws IOException {
        if (session.role() != WebSessions.Role.ADMIN) {
            send(exchange, 403, error("FORBIDDEN", "当前身份无权访问管理员接口"));
            return;
        }
        runAction(exchange, action);
    }

    private void requirePerson(HttpExchange exchange, WebSessions.Session session,
                               BlockingAction action) throws IOException {
        if (session.role() != WebSessions.Role.PERSON) {
            send(exchange, 403, error("FORBIDDEN", "当前身份无权访问个人接口"));
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if ("POST".equals(exchange.getRequestMethod()) && path.startsWith("/api/me/")
                && !path.equals("/api/me/view") && !path.equals("/api/me/takeover")
                && "READ_ONLY".equals(personActionMode())) {
            send(exchange, 403, error("PERSON_TAKEOVER_REQUIRED", "请先进入有记录的人工接管分支"));
            return;
        }
        runAction(exchange, action);
    }

    private String personActionMode() throws IOException {
        try { return host.personActionMode(); }
        catch (Exception unavailable) { throw new IOException("当前运行的接管规则不可用", unavailable); }
    }

    private void runAction(HttpExchange exchange, BlockingAction action) throws IOException {
        try {
            action.run();
        } catch (WorldWebHost.PositionMismatch mismatch) {
            sendPositionMismatch(exchange, mismatch);
        } catch (WorldWebHost.BusyException busy) {
            send(exchange, 503, error("BUSY", "本地写入队列已满，请稍后重试"));
        }
    }

    // ---------------------------------------------------------------- 会话

    private void login(HttpExchange exchange) throws IOException {
        JsonNode body = jsonBody(exchange, LOGIN_FIELDS);
        JsonNode node = body.get("bootstrap");
        if (node == null || !node.isTextual()) {
            send(exchange, 400, error("INVALID", "引导凭据格式不合法"));
            return;
        }
        String candidate = node.textValue();
        String expected = bootstrap.get();
        if (expected == null || candidate.isEmpty()
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8))) {
            send(exchange, 401, error("UNAUTHENTICATED", "引导凭据错误或已被使用"));
            return;
        }
        if (!bootstrap.compareAndSet(expected, null)) {
            send(exchange, 401, error("UNAUTHENTICATED", "引导凭据错误或已被使用"));
            return;
        }
        // 新的管理员登录让此前所有个人/管理员会话立即失效
        sessions.clear();
        String token = sessions.create(WebSessions.Role.ADMIN, null);
        setCookie(exchange, token);
        String next = newBootstrap();
        bootstrap.set(next);
        consoleSink.accept("本机管理员引导凭据（已轮换）：" + next);
        send(exchange, 200, "{\"role\":\"ADMIN\"}");
    }

    private void currentSession(HttpExchange exchange, WebSessions.Session session)
            throws IOException {
        if (session.role() == WebSessions.Role.ADMIN) {
            send(exchange, 200, "{\"role\":\"ADMIN\",\"localAccess\":"+localAccess+"}");
            return;
        }
        send(exchange, 200, "{\"role\":\"PERSON\",\"personId\":\""
                + escape(session.personId()) + "\"}");
    }

    private void logout(HttpExchange exchange, WebSessions.Session session) throws IOException {
        sessions.invalidate(tokenOf(exchange));
        exchange.getResponseHeaders().add("Set-Cookie",
                cookieName + "=; Max-Age=0; HttpOnly; SameSite=Strict; Path=/");
        send(exchange, 200, "{\"role\":\"NONE\"}");
    }

    private void switchPerson(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        if (session.role() != WebSessions.Role.ADMIN) {
            send(exchange, 403, error("FORBIDDEN", "只有管理员可以切换视角"));
            return;
        }
        JsonNode body = jsonBody(exchange, PERSON_FIELDS);
        JsonNode node = body.get("personId");
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            send(exchange, 400, error("INVALID", "人物标识不合法"));
            return;
        }
        String personId = node.textValue();
        try {
            host.roleView(personId);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            send(exchange, 404, error("PERSON_NOT_VISIBLE", "该人物在当前世界不可见"));
            return;
        } catch (Exception failure) {
            send(exchange, 503, error("WORLD_IO", "本地账本读取失败，请稍后重试"));
            return;
        }
        // 切换视角：旧管理员与其它旧会话一律失效，只保留新的人物会话
        sessions.clear();
        String token = sessions.create(WebSessions.Role.PERSON, personId);
        setCookie(exchange, token);
        send(exchange, 200, "{\"role\":\"PERSON\",\"personId\":\"" + escape(personId) + "\"}");
    }

    // ---------------------------------------------------------------- 端点

    private void adminView(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        try {
            send(exchange, 200, mapper.writeValueAsString(host.adminView()));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    /** 管理端详情页：一个页面一个只读请求；读取失败统一对外 503。 */
    private void adminDetails(HttpExchange exchange, String path) throws IOException,
            WorldWebHost.BusyException {
        if (path.startsWith("/api/admin/course/")) {
            Long position = null;
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && !query.isEmpty()) {
                position = queryLong(exchange, "position", null, HISTORY_VIEW_QUERY);
                if (position == null) return;
            }
            try {
                var data = host.courseExport(path.substring(path.lastIndexOf('/') + 1), position);
                send(exchange, 200, mapper.writeValueAsString(data));
            } catch (WorldWebHost.BusyException busy) {
                throw busy;
            } catch (IllegalArgumentException invalid) {
                send(exchange, 400, error("INVALID", invalid.getMessage()));
            } catch (Exception failure) {
                throw new WorldIoFailure();
            }
            return;
        }
        long ownerPage = 1;
        if ("/api/admin/performance".equals(path)) {
            Long requested = queryLong(exchange, "ownerPage", 1L, Set.of("ownerPage"));
            if (requested == null) return;
            if (requested < 1) {
                send(exchange, 400, error("INVALID", "主体页码必须为正数"));
                return;
            }
            ownerPage = requested;
        }
        Object view;
        try {
            view = switch (path) {
                case "/api/admin/company" -> host.companyView();
                case "/api/admin/people" -> host.peopleView();
                case "/api/admin/information" -> host.informationView();
                case "/api/admin/performance" -> host.performanceView(ownerPage);
                case "/api/admin/course" -> host.courseCompetition();
                default -> throw new IllegalArgumentException("未知的管理详情页");
            };
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        if ("/api/admin/people".equals(path) && experimentReport != null) {
            var people = mapper.valueToTree(view);
            ((com.fasterxml.jackson.databind.node.ObjectNode) people).set("experimentReport", experimentReport);
            send(exchange, 200, mapper.writeValueAsString(people));
        } else send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 管理员只读查询；复用严格JSON与同源POST协议，不接收实验策略。 */
    private void recallView(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, PERSON_FIELDS);
        JsonNode person = body.get("personId");
        if (person == null || !person.isTextual() || person.textValue().isBlank()) {
            send(exchange, 400, error("INVALID", "请选择已登记人物"));
            return;
        }
        Object view;
        try {
            view = host.recallView(person.textValue());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "请选择已登记人物"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 管理员判断审计沿用同源、严格请求和身份权限边界。 */
    private void beliefView(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, PERSON_FIELDS);
        JsonNode person = body.get("personId");
        if (person == null || !person.isTextual() || person.textValue().isBlank()) {
            send(exchange, 400, error("INVALID", "请选择已登记人物"));
            return;
        }
        Object view;
        try {
            view = host.beliefView(person.textValue());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "请选择已登记人物"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    private void periodStatement(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, Set.of("companyId", "period"));
        Long period = strictLong(body.get("period"));
        if (!body.path("companyId").isTextual() || period == null || period < 1) {
            send(exchange, 400, error("INVALID", "请选择公司和已采样的账期"));
            return;
        }
        try {
            var result = host.companyPeriodStatement(body.get("companyId").textValue(), period);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException missing) {
            send(exchange, 404, error("NOT_FOUND", "该公司尚无所选期间的期末采样"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    /** POST /api/admin/market-history：只读当前 cut 的真实成交 OHLC。 */
    private void marketHistory(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, MARKET_HISTORY_FIELDS);
        JsonNode symbol = body.get("symbol");
        JsonNode period = body.get("period");
        if (symbol == null || !symbol.isTextual() || period == null || !period.isTextual()) {
            send(exchange, 400, error("INVALID", "symbol 与 period 必须是字符串"));
            return;
        }
        Object view;
        try {
            view = host.marketHistory(symbol.textValue(), period.textValue());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "证券或周期不合法"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** POST /api/admin/performance-history：所选区间的规模、指数、回撤与真实资本流。 */
    private void performanceHistory(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, PERFORMANCE_HISTORY_FIELDS);
        JsonNode owner = body.get("ownerId");
        Long start = strictLong(body.get("startPosition"));
        Long end = strictLong(body.get("endPosition"));
        if (owner == null || !owner.isTextual() || owner.textValue().isBlank()
                || start == null || end == null) {
            send(exchange, 400, error("INVALID",
                    "ownerId 与起止确认位置必须是精确字符串或严格整数"));
            return;
        }
        Object view;
        try {
            view = host.performanceHistory(owner.textValue(), start, end);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * GET /api/admin/history?after=&limit=：已确认历史索引页（只读，仅管理员）。
     *
     * @param exchange 请求
     * @throws IOException              写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void historyIndex(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        Long after = queryLong(exchange, "after", 0L, HISTORY_INDEX_QUERY);
        if (after == null) {
            return;
        }
        Long limit = queryLong(exchange, "limit", 50L, HISTORY_INDEX_QUERY);
        if (limit == null) {
            return;
        }
        if (limit < 1 || limit > WorldRuntime.MAX_HISTORY_PAGE) {
            send(exchange, 400, error("INVALID", "limit 必须在 1 到 "
                    + WorldRuntime.MAX_HISTORY_PAGE + " 之间"));
            return;
        }
        Object view;
        try {
            view = host.historyIndex(after, limit.intValue());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * GET /api/admin/history/view?position=：固定位置的历史只读视图。
     *
     * @param exchange 请求
     * @throws IOException              写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void historyView(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        Long position = queryLong(exchange, "position", null, HISTORY_VIEW_QUERY);
        if (position == null) {
            return;
        }
        Object view;
        try {
            view = host.historyView(position);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "位置不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * GET /api/admin/history/checkpoint?position=：下载该位置的检查点信封。
     *
     * <p>文件名与内容都由服务端生成；不接受任何客户端路径或文件名参数。</p>
     *
     * @param exchange 请求
     * @throws IOException              写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void historyCheckpoint(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        Long position = queryLong(exchange, "position", null, HISTORY_VIEW_QUERY);
        if (position == null) {
            return;
        }
        String body;
        String run;
        try {
            WorldRuntime.Checkpoint checkpoint = host.checkpoint(position);
            run = checkpoint.runId();
            body = mapper.writeValueAsString(checkpoint);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "位置不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        sendAttachment(exchange, "world-checkpoint-" + safeName(run) + "-" + position + ".json",
                body);
    }

    /**
     * POST /api/admin/history/verify：核验上传的检查点信封。
     *
     * @param exchange 请求
     * @throws IOException              写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void historyVerify(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        String body = checkpointBody(exchange);
        if (body == null) {
            return;
        }
        Object verdict;
        try {
            verdict = host.verifyCheckpoint(body);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(verdict));
    }

    /**
     * GET /api/admin/branches?position=：该位置能否派生（与创建同一谓词），并列出已登记子运行。
     *
     * @param exchange 请求
     * @throws IOException               写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void branchList(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        Long position = queryLong(exchange, "position", null, BRANCH_QUERY);
        if (position == null) {
            return;
        }
        WorldRuntime.BranchSupport support;
        try {
            support = host.branchSupport(position);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "位置不合法"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        List<RunLauncher.View> runs;
        try {
            runs = launcher == null ? List.of() : launcher.list();
        } catch (IOException unreadable) {
            send(exchange, 503, error("RUN_INDEX_UNREADABLE", "运行索引不可读"));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("parentRunId", host.runId());
        body.put("position", Long.toString(position));
        body.put("cutPosition", Long.toString(support.cutPosition()));
        body.put("supported", support.supported());
        body.put("reasons", support.reasons());
        body.put("branches", runs);
        body.put("launcher", launcher != null);
        send(exchange, 200, mapper.writeValueAsString(body));
    }

    /**
     * POST /api/admin/branches：在父运行已确认边界创建子档（只落子档与索引，不启动进程）。
     *
     * @param exchange 请求
     * @throws IOException 写响应失败
     */
    private void createBranch(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, BRANCH_CREATE_FIELDS);
        Long position = strictLong(body.get("position"));
        JsonNode child = body.get("childRunId");
        JsonNode kindNode = body.get("kind");
        JsonNode noteNode = body.get("note");
        if (position == null || position < 1) {
            send(exchange, 400, error("INVALID", "位置必须是已确认的正整数"));
            return;
        }
        if (child == null || !child.isTextual() || child.textValue().isBlank()) {
            send(exchange, 400, error("INVALID", "子运行标识不能为空"));
            return;
        }
        if (kindNode == null || !kindNode.isTextual()
                || noteNode == null || !noteNode.isTextual()) {
            send(exchange, 400, error("INVALID", "kind 与 note 必须是字符串"));
            return;
        }
        if (noteNode.textValue().length() > 200) {
            send(exchange, 400, error("INVALID", "注记不能超过 200 字"));
            return;
        }
        BranchOrigin.Kind kind = switch (kindNode.textValue()) {
            case "operator" -> BranchOrigin.Kind.OPERATOR_BRANCH;
            case "god" -> BranchOrigin.Kind.GOD_TAKEOVER;
            default -> null;
        };
        if (kind == null) {
            send(exchange, 400, error("INVALID", "kind 只能是 operator 或 god"));
            return;
        }
        WorldRuntime.BranchReceipt receipt;
        try {
            receipt = host.createBranch(child.textValue(), position, kind, noteNode.textValue());
        } catch (BranchRejectedException rejected) {
            send(exchange, 409, rejection(rejected.code(), rejected.getMessage()));
            return;
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "分支参数不合法"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", receipt.childRunId());
        result.put("status", "CREATED");
        result.put("firstPosition", Long.toString(receipt.firstPosition()));
        result.put("parentPosition", Long.toString(receipt.parentPosition()));
        send(exchange, 200, mapper.writeValueAsString(result));
    }

    /**
     * GET /api/admin/runs：当前运行来源 + 本进程管理的子运行真实状态。
     *
     * @param exchange 请求
     * @throws IOException               写响应失败
     * @throws WorldWebHost.BusyException 队列满
     */
    private void runsView(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        WorldWebHost.RunIdentity identity;
        try {
            identity = host.runIdentity();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        List<RunLauncher.View> runs;
        try {
            runs = launcher == null ? List.of() : launcher.list();
        } catch (IOException unreadable) {
            send(exchange, 503, error("RUN_INDEX_UNREADABLE", "运行索引不可读"));
            return;
        }
        Map<String, Object> current = new LinkedHashMap<>();
        current.put("runId", identity.runId());
        current.put("parentRunId", identity.parentRunId());
        current.put("parentPosition", Long.toString(identity.parentPosition()));
        current.put("position", Long.toString(identity.position()));
        current.put("firstPosition", Long.toString(identity.firstPosition()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("current", current);
        String personMode = personActionMode();
        if (personMode != null) body.put("personActionMode", personMode);
        body.put("launcher", launcher != null);
        body.put("maxRuns", launcher == null ? 0 : launcher.config().maxRuns());
        body.put("active", launcher == null ? 0 : launcher.activeCount());
        body.put("runs", runs);
        send(exchange, 200, mapper.writeValueAsString(body));
    }

    /**
     * 解析 {@code /api/admin/runs/<id>/(start|stop|enter)}；形状不符返回 null（走 404）。
     *
     * @param path 请求路径
     * @return 动作名；不是运行动作路径时为 null
     */
    private static String runActionPath(String path) {
        if (!path.startsWith(RUNS_PATH + "/")) {
            return null;
        }
        String rest = path.substring(RUNS_PATH.length() + 1);
        String action = rest.endsWith("/start") ? "start"
                : rest.endsWith("/stop") ? "stop"
                : rest.endsWith("/enter") ? "enter" : null;
        if (action == null) {
            return null;
        }
        String id = rest.substring(0, rest.length() - action.length() - 1);
        return id.isEmpty() || id.contains("/") ? null : action;
    }

    /** 先封存当前父档切点，再复用本机运行管理器启动子档并换取相应身份的会话。 */
    private synchronized void personTakeover(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException, WorldWebHost.PositionMismatch {
        boolean personal = session.role() == WebSessions.Role.PERSON;
        JsonNode args = jsonBody(exchange, personal ? Set.of("expectedPosition") : Set.of("personId", "expectedPosition"));
        String person = personal ? session.personId() : requiredText(args, "personId");
        Long expected = strictLong(args.get("expectedPosition"));
        if (expected == null || expected <= 0) throw new IllegalArgumentException("接管位置或本人观察凭据无效");
        if (launcher == null) {
            send(exchange, 409, error("LAUNCHER_UNAVAILABLE", "当前进程没有子运行启动器"));
            return;
        }
        try {
            var cut = host.takeoverCut(person, expected, personal,
                    new edu.cufe.auction.world.BranchRepository(launcher.config().runsDir()));
            try {
                launcher.start(cut.runId());
            } catch (RunLauncher.Rejected e) {
                if (!"ALREADY_RUNNING".equals(e.code())) throw e;
            }
            var entry = launcher.enter(cut.runId(), personal ? person : null);
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("location", entry.location()); result.put("runId", cut.runId()); result.put("personId", person);
            if (!personal) {
                result.put("parentRunId", host.runId()); result.put("parentPosition", Long.toString(cut.parentPosition()));
            }
            synchronized (sessions) {
                if (resolveSession(exchange).filter(session::equals).isEmpty()) {
                    send(exchange, 401, error("UNAUTHENTICATED", "初始会话已失效，请重新进入"));
                    return;
                }
                exchange.getResponseHeaders().add("Set-Cookie", entry.setCookie());
                send(exchange, 200, mapper.writeValueAsString(result));
            }
        } catch (WorldWebHost.PositionMismatch | WorldWebHost.BusyException e) {
            throw e;
        } catch (BranchRejectedException e) {
            send(exchange, 409, rejection(personal ? "TAKEOVER_UNAVAILABLE" : e.code(),
                    personal ? "当前无法建立接管分支" : e.getMessage()));
        } catch (RunLauncher.Rejected e) {
            send(exchange, 409, rejection(personal ? "TAKEOVER_UNAVAILABLE" : e.code(),
                    personal ? "当前无法进入接管分支" : e.getMessage()));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception unavailable) {
            throw new IOException("无法打开接管分支", unavailable);
        }
    }

    /**
     * POST /api/admin/runs/&lt;id&gt;/(start|stop|enter)：只操作本进程自有的子运行。
     *
     * @param exchange 请求
     * @param path     请求路径
     * @throws IOException 写响应失败
     */
    private void runAction(HttpExchange exchange, String path) throws IOException {
        String action = runActionPath(path);
        String rest = path.substring(RUNS_PATH.length() + 1);
        String runId = rest.substring(0, rest.length() - action.length() - 1);
        if (launcher == null) {
            send(exchange, 409, error("LAUNCHER_UNAVAILABLE",
                    "本进程没有启动器（创建可以，启动需要父进程带启动器）"));
            return;
        }
        if ("enter".equals(action)) {
            RunLauncher.Entry entry;
            try {
                entry = launcher.enter(runId);
            } catch (RunLauncher.Rejected rejected) {
                send(exchange, 409, rejection(rejected.code(), rejected.getMessage()));
                return;
            }
            exchange.getResponseHeaders().add("Set-Cookie", entry.setCookie());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("location", entry.location());
            send(exchange, 200, mapper.writeValueAsString(body));
            return;
        }
        RunLauncher.View view;
        try {
            view = "start".equals(action) ? launcher.start(runId) : launcher.stop(runId);
        } catch (RunLauncher.Rejected rejected) {
            int status = "RUN_NOT_FOUND".equals(rejected.code()) ? 404 : 409;
            send(exchange, status, rejection(rejected.code(), rejected.getMessage()));
            return;
        } catch (IOException unreadable) {
            send(exchange, 503, error("RUN_INDEX_UNREADABLE", "运行索引不可读"));
            return;
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * POST /api/session/handoff：分支子进程专用。凭据正确时签发本运行的新会话，或（probe）
     * 只回报身份供父进程健康核验。
     *
     * <p>凭据不因 logout 失效、也不一次用尽：它绑的是子进程生命期，所以重复进入与
     * “子进程内退出后再进入”都能拿到新 cookie；子进程退出后父进程只剩明确的
     * {@code HANDOFF_EXPIRED}。</p>
     *
     * @param exchange 请求
     * @throws IOException 写响应失败
     */
    private void handoff(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, HANDOFF_FIELDS);
        JsonNode tokenNode = body.get("token");
        JsonNode probeNode = body.get("probe");
        if (tokenNode == null || !tokenNode.isTextual()) {
            send(exchange, 400, error("INVALID", "凭据格式不合法"));
            return;
        }
        if (probeNode != null && !probeNode.isBoolean()) {
            send(exchange, 400, error("INVALID", "probe 必须是布尔值"));
            return;
        }
        boolean probe = probeNode != null && probeNode.booleanValue();
        if (!RunLauncher.tokenMatches(handoffToken, tokenNode.textValue())) {
            send(exchange, 401, error("UNAUTHENTICATED", "此次启动的进入凭据无效或已失效"));
            return;
        }
        WorldWebHost.RunIdentity identity;
        try {
            identity = host.runIdentity();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        if (!probe) {
            // 每次进入都换一个新会话；不清空既有会话，父/子在各自端口退出互不影响。
            if (body.has("personId")) {
                String person = requiredText(body, "personId");
                if (!"TAKEOVER".equals(personActionMode())) {
                    send(exchange, 403, error("FORBIDDEN", "此分支不是人工接管分支")); return;
                }
                try { host.roleView(person); }
                catch (Exception unavailable) { send(exchange, 403, error("FORBIDDEN", "人物无效")); return; }
                setCookie(exchange, sessions.create(WebSessions.Role.PERSON, person));
            } else {
                setCookie(exchange, sessions.create(WebSessions.Role.ADMIN, null));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("runId", identity.runId());
        result.put("parentRunId", identity.parentRunId());
        result.put("parentPosition", Long.toString(identity.parentPosition()));
        result.put("position", Long.toString(identity.position()));
        result.put("firstPosition", Long.toString(identity.firstPosition()));
        send(exchange, 200, mapper.writeValueAsString(result));
    }

    /** 带稳定原因码的拒绝响应体（页面按码显示，不解析自由文本）。 */
    private static String rejection(String code, String message) {
        return "{\"error\":\"REJECTED\",\"code\":\"" + escape(code) + "\",\"message\":\""
                + escape(message) + "\"}";
    }

    /** 读取核验请求体：只收 JSON 文本，按专门上限有界读取，不接触任何文件路径。 */
    private String checkpointBody(HttpExchange exchange) throws IOException {
        requireJsonType(exchange);
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length) > MAX_CHECKPOINT_BYTES) {
                    send(exchange, 413, error("BODY_TOO_LARGE", "检查点过大"));
                    return null;
                }
            } catch (NumberFormatException malformed) {
                send(exchange, 400, error("INVALID", "请求头不合法"));
                return null;
            }
        }
        byte[] raw = readBounded(exchange.getRequestBody(), MAX_CHECKPOINT_BYTES);
        if (raw == null) {
            send(exchange, 413, error("BODY_TOO_LARGE", "检查点过大"));
            return null;
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /**
     * 解析单个十进制查询参数。
     *
     * <p>只接受十进制数字；未列出的参数、重复参数、非法数字与缺失必填项一律 400。</p>
     *
     * @param exchange 请求
     * @param name     参数名
     * @param fallback 缺省值；为 null 表示必填
     * @param allowed  允许出现的参数名集合
     * @return 参数值；已发送错误响应时返回 null
     * @throws IOException 写响应失败
     */
    private Long queryLong(HttpExchange exchange, String name, Long fallback, Set<String> allowed)
            throws IOException {
        String raw = exchange.getRequestURI().getRawQuery();
        String found = null;
        if (raw != null && !raw.isEmpty()) {
            for (String part : raw.split("&")) {
                if (part.isEmpty()) {
                    continue;
                }
                int eq = part.indexOf('=');
                String key = eq < 0 ? part : part.substring(0, eq);
                if (!allowed.contains(key)) {
                    send(exchange, 400, error("INVALID", "存在未知参数：" + key));
                    return null;
                }
                if (key.equals(name)) {
                    if (found != null) {
                        send(exchange, 400, error("INVALID", "参数重复：" + name));
                        return null;
                    }
                    found = eq < 0 ? "" : part.substring(eq + 1);
                }
            }
        }
        if (found == null) {
            if (fallback == null) {
                send(exchange, 400, error("INVALID", "缺少参数：" + name));
                return null;
            }
            return fallback;
        }
        if (!found.matches("[0-9]{1,18}")) {
            send(exchange, 400, error("INVALID", name + " 必须是十进制整数"));
            return null;
        }
        return Long.parseLong(found);
    }

    /** 附件名只保留安全字符：文件名由服务端生成，客户端无法指定。 */
    private static String safeName(String raw) {
        return raw == null ? "run" : raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** 以附件形式返回服务端生成的 JSON 文本；不落盘。 */
    private void sendAttachment(HttpExchange exchange, String fileName, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Content-Disposition",
                "attachment; filename=\"" + fileName + "\"");
        securityHeaders(exchange);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /** 两个只读管理员入口都经过统一身份验证，不开放角色原始审计。 */
    private void mediaOverview(HttpExchange exchange, String path)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = path.equals("/api/admin/media") ? host.mediaAudit()
                    : path.equals("/api/admin/interview") ? host.interviewAudit()
                    : path.equals("/api/admin/dialogue") ? host.dialogueAudit()
                    : path.equals("/api/admin/evidence") ? host.evidenceAudit()
                    : path.equals("/api/admin/social") ? host.socialAudit()
                    : host.liveCapabilities();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 选择稿件后读取真实原始版本，未知字段和不明确标识直接拒绝。 */
    private void mediaStory(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, Set.of("organizationPartyId", "storyId", "expectedPosition"));
        JsonNode organization = body.get("organizationPartyId");
        JsonNode story = body.get("storyId");
        Long expected = strictLong(body.get("expectedPosition"));
        if (organization == null || !organization.isTextual() || organization.textValue().isBlank()
                || story == null || !story.isTextual() || story.textValue().isBlank()
                || expected == null || expected < 1) {
            send(exchange, 400, error("INVALID", "请选择媒体机构与稿件"));
            return;
        }
        Object view;
        try {
            view = host.mediaStory(organization.textValue(), story.textValue(), expected);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新采编页面后重新选择"));
            return;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "当前档案没有此机构稿件"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    private void listKeys(HttpExchange exchange) throws IOException {
        List<Map<String, Object>> slots = new ArrayList<>();
        for (KeySlots.SlotView view : keys.views()) {
            slots.add(Map.of("slotId", view.slotId(), "masked", view.masked(),
                    "configured", view.configured()));
        }
        send(exchange, 200, mapper.writeValueAsString(Map.of("slots", slots)));
    }

    private void reveal(HttpExchange exchange, String slotId) throws IOException {
        JsonNode body = jsonBody(exchange, REVEAL_FIELDS);
        JsonNode confirm = body.get("confirm");
        if (confirm == null || !confirm.isBoolean() || !confirm.booleanValue()) {
            send(exchange, 400, "{\"error\":\"CONFIRM_REQUIRED\",\"message\":\"需要布尔确认\"}");
            return;
        }
        if (!keys.configured()) {
            send(exchange, 409, error("NO_MODEL_KEYS", "模型凭据未配置"));
            return;
        }
        String secret;
        try {
            secret = keys.credential(slotId);
        } catch (IllegalArgumentException unknown) {
            send(exchange, 404, error("UNKNOWN_SLOT", "没有这个槽位"));
            return;
        }
        send(exchange, 200, mapper.writeValueAsString(Map.of(
                "slotId", slotId, "secret", secret)));
    }

    /** GET /api/admin/routes：固定提供方/地址、未连接状态与五场景配置。 */
    private void readRoutes(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        send(exchange, 200, routesJson());
    }

    /** POST /api/admin/routes：全量替换，成功后才发布 revision。 */
    private void replaceRoutes(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, ROUTE_REPLACE_FIELDS);
        JsonNode revisionNode = body.get("expectedRevision");
        Long expected = revisionNode != null && revisionNode.isTextual()
                ? canonicalLong(revisionNode.textValue()) : null;
        JsonNode array = body.get("routes");
        if (expected == null || array == null || !array.isArray()
                || array.size() != SceneRoutes.Scene.values().length) {
            send(exchange, 400, error("INVALID", "expectedRevision 或 routes 不合法"));
            return;
        }
        List<SceneRoutes.Route> parsed = new ArrayList<>();
        for (JsonNode node : array) {
            SceneRoutes.Route route = parseRoute(node);
            if (route == null) {
                send(exchange, 400, error("INVALID", "路由字段不合法或含未允许字段"));
                return;
            }
            parsed.add(route);
        }
        try {
            if (!"SCRIPTED".equals(liveState().phase())) host.replaceRoutes(expected, parsed);
            else routes.replace(expected, parsed);
            send(exchange, 200, routesJson());
        } catch (SceneRoutes.RevisionMismatch mismatch) {
            send(exchange, 409, "{\"error\":\"REVISION_MISMATCH\","
                    + "\"message\":\"配置已被他人修改，请刷新\",\"revision\":\""
                    + mismatch.currentRevision() + "\"}");
        } catch (IOException failure) {
            send(exchange, 503, error("ROUTES_IO", "场景路由写入失败，旧配置保持不变"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "路由取值不合法"));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private String routesJson() throws IOException, WorldWebHost.BusyException {
        SceneRoutes.Snapshot snapshot = routes.view();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("revision", Long.toString(snapshot.revision()));
        root.put("provider", SceneRoutes.PROVIDER);
        root.put("baseUrl", SceneRoutes.BASE_URL);
        root.put("connected", !"SCRIPTED".equals(liveState().phase()));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SceneRoutes.Route route : snapshot.routes()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("scene", route.scene().id());
            row.put("sceneLabel", route.scene().label());
            row.put("slotId", route.slotId());
            row.put("model", route.model());
            row.put("enabled", route.enabled());
            row.put("maxCalls", route.maxCalls());
            row.put("maxTotalTokens", route.maxTotalTokens());
            row.put("maxOutputTokens", route.maxOutputTokens());
            row.put("maxConcurrency", route.maxConcurrency());
            if (route.budgetPolicy() != null) row.put("budgetPolicy", route.budgetPolicy());
            if (route.providerPolicy() != null) row.put("providerPolicy", route.providerPolicy());
            rows.add(row);
        }
        root.put("routes", rows);
        return mapper.writeValueAsString(root);
    }

    /** 严格解析单条路由：只允许契约字段，类型必须精确。 */
    private static SceneRoutes.Route parseRoute(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (var names = node.fieldNames(); names.hasNext(); ) {
            if (!ROUTE_FIELDS.contains(names.next())) {
                return null;
            }
        }
        JsonNode scene = node.get("scene");
        JsonNode slot = node.get("slotId");
        JsonNode model = node.get("model");
        JsonNode enabled = node.get("enabled");
        Integer calls = intField(node.get("maxCalls"));
        JsonNode tokens = node.path("maxTotalTokens");
        Long total = tokens.isIntegralNumber() && tokens.canConvertToLong() ? tokens.longValue() : null;
        Integer output = intField(node.get("maxOutputTokens"));
        Integer concurrency = intField(node.get("maxConcurrency"));
        JsonNode policy = node.get("budgetPolicy");
        if (policy != null && !policy.isTextual()) return null;
        JsonNode providerPolicy = node.get("providerPolicy");
        if (providerPolicy != null && !providerPolicy.isTextual()) return null;
        if (scene == null || !scene.isTextual() || slot == null || !slot.isTextual()
                || model == null || !model.isTextual() || enabled == null || !enabled.isBoolean()
                || calls == null || total == null || output == null || concurrency == null) {
            return null;
        }
        try {
            return new SceneRoutes.Route(SceneRoutes.Scene.fromId(scene.textValue()),
                    slot.textValue(), model.textValue(), enabled.booleanValue(),
                    calls, total, output, concurrency, policy == null ? null : policy.textValue(),
                    providerPolicy == null ? null : providerPolicy.textValue());
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    /** 只接受严格 JSON 整数且在 int 范围内。 */
    private static Integer intField(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        return node.intValue();
    }

    /** 规范十进制字符串 → long；否则 null。 */
    private static Long canonicalLong(String text) {
        if (text == null || !text.matches("(0|[1-9][0-9]*)")) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    /** 读取同一writer采样的模型状态；不把自由异常文本发送给浏览器。 */
    private WorldWebHost.LiveStatus liveState() throws IOException, WorldWebHost.BusyException {
        try {
            return host.liveStatus();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void opsLaborMandates(HttpExchange exchange, String method) throws IOException, WorldWebHost.BusyException {
        try {
            var body = "POST".equals(method) ? jsonBody(exchange, Set.of("action","expectedPosition","ownerId","personPartyId","grantId","budget","endsAt","permissions")) : null;
            Long expected = body == null ? Long.valueOf(0) : strictLong(body.get("expectedPosition"));
            if (expected == null || body != null && expected <= 0) throw new IllegalArgumentException("需要有效的确认帧");
            var view = host.opsLaborMandates(body, expected, body == null ? null : strictLong(body.get("endsAt")));
            send(exchange,200,mapper.writeValueAsString(view));
        } catch (WorldWebHost.PositionMismatch stale) {
            send(exchange,409,error("VERSION_MISMATCH","账本已有新帧，请刷新再办理"));
        } catch (IllegalArgumentException invalid) {
            send(exchange,400,error("INVALID",invalid.getMessage()));
        } catch (IllegalStateException conflict) {
            send(exchange,409,error("UNAVAILABLE",conflict.getMessage()));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void founderMandates(HttpExchange exchange, String method) throws IOException, WorldWebHost.BusyException {
        try {
            Map<String,Object> view;
            if ("POST".equals(method)) {
                var body = jsonBody(exchange, Set.of("action", "expectedPosition", "ownerId", "grantId"));
                var expected = strictLong(body.get("expectedPosition"));
                if (expected == null || !body.path("ownerId").isTextual() || !body.path("action").isTextual()
                        || (body.has("grantId") && !body.path("grantId").isTextual())) {
                    throw new IllegalArgumentException("需要有效的股东标识、操作和确认帧");
                }
                view = host.changeFounderMandate(expected, body.path("action").asText(), body.path("ownerId").asText(),
                        body.has("grantId") ? body.path("grantId").textValue() : null);
            } else view = host.founderMandates();
            send(exchange, 200, mapper.writeValueAsString(view));
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("VERSION_MISMATCH", "账本已有新帧，请刷新再办理"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException rejected) {
            send(exchange, 409, error("UNAVAILABLE", rejected.getMessage()));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    /** 服务端连续角色运行；沿用管理员会话与同源校验，不靠浏览器计时器推进。 */
    private void autonomyAction(HttpExchange exchange, String method)
            throws IOException, WorldWebHost.BusyException {
        JsonNode body = "POST".equals(method) ? jsonBody(exchange,
                Set.of("action", "expectedPosition", "expectedRevision", "targetMillis", "stepMillis")) : null;
        try {
            if ("POST".equals(method)) {
                String action = body.path("action").asText();
                if ("stop".equals(action)) host.stopAutonomy();
                else if ("start".equals(action) || "startMarket".equals(action)) {
                    Long position = strictLong(body.get("expectedPosition"));
                    Long revision = strictLong(body.get("expectedRevision"));
                    Long target = strictLong(body.get("targetMillis"));
                    Long step = strictLong(body.get("stepMillis"));
                    if (position == null || revision == null || target == null || step == null)
                        throw new IllegalArgumentException("启动参数缺失");
                    if (!keys.configured()) {
                        send(exchange, 409, error("NO_MODEL_KEYS", "模型凭据未配置"));
                        return;
                    }
                    if ("startMarket".equals(action)) host.startMarketParticipation(position, revision, target, step);
                    else host.startAutonomy(position, revision, target, step);
                } else throw new IllegalArgumentException("未知操作");
            }
            send(exchange, 200, mapper.writeValueAsString(host.autonomyStatus()));
        } catch (WorldWebHost.PositionMismatch | SceneRoutes.RevisionMismatch changed) {
            send(exchange, 409, error("VERSION_MISMATCH", "世界或模型配置已变化，请刷新后再开始"));
        } catch (WorldWebHost.SceneRejected rejected) {
            send(exchange, 400, error("INVALID", rejected.getMessage()));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "目标须在未来180日内，本版本决策窗口固定为1小时"));
        } catch (IllegalStateException unavailable) {
            send(exchange, 409, error("UNAVAILABLE", "须使用模型世界，处理暂停或在途决定；规则档不能混用"));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    /** 管理员明确发起单轮或控制处理，权限与同源检查已由统一路由完成。 */
    private void liveAction(HttpExchange exchange, String path)
            throws IOException, WorldWebHost.BusyException {
        boolean start = path.endsWith("/start");
        JsonNode body = jsonBody(exchange, start ? LIVE_START_FIELDS : LIVE_CONTROL_FIELDS);
        if (start && !keys.configured()) {
            send(exchange, 409, error("NO_MODEL_KEYS", "模型凭据未配置"));
            return;
        }
        Long position = strictLong(body.get("expectedPosition"));
        Long revision = start ? strictLong(body.get("expectedRevision")) : 0L;
        if (position == null || position < 0 || revision == null || revision < 0) {
            send(exchange, 400, error("INVALID", "记录序号与配置版本必须是非负整数"));
            return;
        }
        List<String> persons = new ArrayList<>();
        String scene = null;
        String companyId = null;
        if (start) {
            JsonNode array = body.get("persons");
            if (array == null || !array.isArray() || array.size() < 1 || array.size() > 4) {
                send(exchange, 400, error("INVALID", "请选择一到四位不同人物"));
                return;
            }
            for (JsonNode person : array) {
                if (!person.isTextual()
                        || persons.contains(person.textValue())) {
                    send(exchange, 400, error("INVALID", "人物不在允许列表或被重复选择"));
                    return;
                }
                persons.add(person.textValue());
            }
            JsonNode sceneNode = body.get("scene");
            if (sceneNode != null) {
                if (!sceneNode.isTextual() || sceneNode.textValue().isBlank()) {
                    send(exchange, 400, error("INVALID", "本轮场景必须是已知场景标识"));
                    return;
                }
                try {
                    SceneRoutes.Scene.fromId(sceneNode.textValue());
                } catch (RuntimeException unknown) {
                    send(exchange, 400, error("INVALID", "本轮场景必须是已知场景标识"));
                    return;
                }
                scene = sceneNode.textValue();
            }
            JsonNode companyNode = body.get("companyId");
            if (companyNode != null) {
                if (!companyNode.isTextual() || companyNode.textValue().isBlank()) {
                    send(exchange, 400, error("INVALID", "公司标识必须是非空文本"));
                    return;
                }
                companyId = companyNode.textValue();
            }
            boolean governance = WorldWebHost.SCENE_GOVERNANCE.equals(scene);
            if (companyId != null && !governance) {
                send(exchange, 400, error("INVALID", "只有公司治理轮可以绑定公司"));
                return;
            }
            if (governance && companyId == null) {
                send(exchange, 400, error("INVALID", "公司治理轮必须绑定真实公司"));
                return;
            }
        }
        try {
            switch (path) {
                case "/api/admin/live/start" -> host.startLiveRound(position, revision, persons,
                        scene, companyId);
                case "/api/admin/live/stop" -> host.stopLiveRound(position);
                case "/api/admin/live/pause" -> host.pauseLive(position);
                case "/api/admin/live/resume" -> host.resumeLive(position);
                default -> throw new IllegalArgumentException("未知操作");
            }
            send(exchange, 200, mapper.writeValueAsString(liveState()));
        } catch (WorldWebHost.SceneRejected rejected) {
            // 场景/公司/资格拒绝：无副作用，回显服务端自述的可公开原因。
            send(exchange, 400, error("INVALID", rejected.getMessage()));
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "世界记录已变化，请刷新后重新选择操作"));
        } catch (SceneRoutes.RevisionMismatch mismatch) {
            send(exchange, 409, error("REVISION_MISMATCH", "场景配置已变化，请核对后再开始"));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "人物或操作参数不合法"));
        } catch (IllegalStateException unavailable) {
            send(exchange, 409, error("LIVE_UNAVAILABLE", "当前无法执行，请核对运行模式、暂停状态或在途请求"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void advance(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, ADVANCE_FIELDS);
        Long expected = strictLong(body.get("expectedPosition"));
        Long target = strictLong(body.get("targetMillis"));
        if (expected == null || target == null || expected < 0 || target < 0) {
            send(exchange, 400, error("INVALID", "记录序号或模拟时点格式不合法"));
            return;
        }
        try {
            long position = host.advance(expected, target);
            send(exchange, 200, "{\"position\":\"" + position + "\"}");
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, "{\"error\":\"POSITION_MISMATCH\",\"message\":\"记录已变化，请刷新\","
                    + "\"position\":\"" + mismatch.position() + "\"}");
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "目标模拟时点不能早于当前时点"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    /**
     * 本人预约投影：只返回本人参与的协调事实与本人可达联系入口。
     *
     * @param exchange 请求
     * @param session  已认证人物会话
     * @throws IOException              写回失败
     * @throws WorldWebHost.BusyException 写入队列已满
     */
    private void interviewMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.personalInterviewPage(session.personId());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    private void siteVisitAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("observedMillis","expectedStage","commandId","requestId","action"));
            var result = host.scheduleSiteVisit(session.personId(), researchInteger(body,"observedMillis"), requiredText(body,"expectedStage"),
                    requiredText(body,"commandId"), requiredText(body,"requestId"), requiredText(body,"action"));
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalStateException stale) {
            send(exchange, 409, error("VISIT_CHANGED", "行程或时点已变化，请刷新后核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "当前无法排程此现场采访动作"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void withdrawPublishedStory(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException, WorldWebHost.PositionMismatch {
        try {
            var body = jsonBody(exchange, Set.of("commandId", "observationToken", "storyId", "expectedPublicVersion", "publicReason"));
            var draft = new edu.cufe.auction.world.WorldRoleSession.MediaWithdrawalDraft(requiredText(body, "storyId"),
                    researchInteger(body, "expectedPublicVersion"),
                    edu.cufe.auction.world.MediaModel.WithdrawalReason.valueOf(requiredText(body, "publicReason")));
            var result = host.withdrawPublishedStory(session.personId(), researchInteger(body, "observationToken"),
                    requiredText(body, "commandId"), draft);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.PositionMismatch | WorldWebHost.BusyException failure) {
            throw failure;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "请核对本社已刊稿件、公开版本及撤稿原因"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void newsletters(HttpExchange exchange, WebSessions.Session session) throws IOException, WorldWebHost.BusyException {
        try {
            if ("GET".equals(exchange.getRequestMethod())) {
                send(exchange, 200, mapper.writeValueAsString(host.personalWebPage(session.personId(), PersonalObservations.Page.NEWSLETTERS)));
                return;
            }
            var body = jsonBody(exchange, Set.of("action", "target", "observedMillis", "commandId"));
            String action = requiredText(body, "action");
            if (!Set.of("JOIN", "LEAVE", "RELEASE_TURN").contains(action)) throw new IllegalArgumentException("未知试刊动作");
            String command = requiredText(body, "commandId");
            var result = host.newsletterAction(session.personId(), researchInteger(body, "observedMillis"), command,
                    action, requiredText(body, "target"));
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalStateException changed) {
            send(exchange, 409, error("NEWSLETTER_CHANGED", "本人状态或时点已变化，请刷新后核对。"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "请核对试刊、本人发言及命令编号。"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void namedLabor(HttpExchange exchange, WebSessions.Session session) throws IOException, WorldWebHost.BusyException {
        try {
            if ("GET".equals(exchange.getRequestMethod())) {
                send(exchange, 200, mapper.writeValueAsString(host.namedLabor(session.personId())));
                return;
            }
            var body = jsonBody(exchange, Set.of("observedMillis", "commandId", "tool", "args"));
            if (!body.path("args").isObject()) throw new IllegalArgumentException("缺少业务字段");
            var receipt = host.scheduleNamedLabor(session.personId(), researchInteger(body, "observedMillis"),
                    requiredText(body, "commandId"), requiredText(body, "tool"), body.get("args"));
            send(exchange, 200, mapper.writeValueAsString(receipt));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalStateException stale) {
            send(exchange, 409, error("LABOR_CHANGED", "本人合同状态或时点已变化，请刷新。"));
        } catch (IllegalArgumentException | ArithmeticException | com.fasterxml.jackson.core.JsonProcessingException invalid) {
            send(exchange, 400, error("INVALID", "请核对本人可办理的合同、资料版本、报酬及期限。"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void propertyIdentity(HttpExchange exchange, WebSessions.Session person) throws IOException, WorldWebHost.BusyException {
        try {
            Object result;
            if ("GET".equals(exchange.getRequestMethod())) {
                Long cut=null;
                if (exchange.getRequestURI().getRawQuery()!=null && !exchange.getRequestURI().getRawQuery().isEmpty()) {
                    cut=queryLong(exchange,"position",null,Set.of("position"));
                    if (cut==null) return;
                    if (cut<1) throw new IllegalArgumentException("确认位置必须为正数");
                }
                result=person==null ? host.propertyIdentities(cut) : host.propertyIdentity(person.personId(),cut);
            } else {
                if (exchange.getRequestURI().getRawQuery()!=null) throw new IllegalArgumentException("登记使用当前人物会话");
                var body=jsonBody(exchange,Set.of("observedMillis","commandId"));
                result=host.registerPropertyIdentity(person.personId(),researchInteger(body,"observedMillis"),requiredText(body,"commandId"));
            }
            send(exchange,200,mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange,400,error("INVALID",invalid.getMessage()));
        } catch (IllegalStateException conflict) {
            send(exchange,409,error("UNAVAILABLE",conflict.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void personalOrders(HttpExchange exchange, WebSessions.Session session) throws IOException, WorldWebHost.BusyException {
        try {
            if ("GET".equals(exchange.getRequestMethod())) {
                send(exchange, 200, mapper.writeValueAsString(host.personalOrders(session.personId())));
                return;
            }
            var body = jsonBody(exchange, Set.of("action", "commandId", "observedMillis", "accountId",
                    "symbol", "side", "limitPrice", "quantity", "orderRef"));
            String action = requiredText(body, "action");
            if ("OPEN_ACCOUNT".equals(action) && body.size() == 3) {
                var result = host.openPersonalAccount(session.personId(), researchInteger(body, "observedMillis"),
                        requiredText(body, "commandId"));
                send(exchange, 200, mapper.writeValueAsString(result));
                return;
            }
            String account = requiredText(body, "accountId");
            edu.cufe.auction.world.PersonalOrderDesk.Instruction draft;
            if ("LIMIT".equals(action) && body.size() == 8) {
                String price = requiredText(body, "limitPrice");
                if (!price.matches("(0|[1-9][0-9]*)([.][0-9]{1,2})?")) throw new IllegalArgumentException("限价");
                draft = new edu.cufe.auction.world.PersonalOrderDesk.Instruction(action, account, requiredText(body, "symbol"),
                        edu.cufe.auction.model.Side.valueOf(requiredText(body, "side")), new java.math.BigDecimal(price),
                        researchInteger(body, "quantity"), null);
            } else if ("MARKET".equals(action) && body.size() == 7) {
                draft = new edu.cufe.auction.world.PersonalOrderDesk.Instruction(action, account, requiredText(body, "symbol"),
                        edu.cufe.auction.model.Side.valueOf(requiredText(body, "side")), null,
                        researchInteger(body, "quantity"), null);
            } else if ("CANCEL".equals(action) && body.size() == 5) {
                draft = new edu.cufe.auction.world.PersonalOrderDesk.Instruction(action, account, null, null, null, 0L,
                        requiredText(body, "orderRef"));
            } else {
                throw new IllegalArgumentException("未知订单或字段");
            }
            var result = host.personalOrder(session.personId(), researchInteger(body, "observedMillis"),
                    requiredText(body, "commandId"), draft);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalStateException stale) {
            send(exchange, 409, error("ORDER_CHANGED", "请刷新本人可用账户和活动委托。"));
        } catch (ArithmeticException | IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", "该个人委托无法排程，请核对本人账户、证券及委托参数。"));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void interviewCoordination(HttpExchange exchange, WebSessions.Session session) throws IOException, WorldWebHost.BusyException {
        try {
            var body=jsonBody(exchange, Set.of("observedMillis","commandId","action","toPartyId","topic",
                    "windowStartMillis","windowEndMillis","durationMillis","requestId","startMillis"));
            long observed=researchInteger(body,"observedMillis");
            String command=requiredText(body,"commandId");
            edu.cufe.auction.world.WorldRoleSession.InterviewInviteDraft invite=null;
            edu.cufe.auction.world.WorldRoleSession.InterviewRespondDraft respond=null;
            switch(requiredText(body,"action")) {
                case "INVITE" -> {
                    if (body.size()!=8) throw new IllegalArgumentException("邀请字段");
                    invite=new edu.cufe.auction.world.WorldRoleSession.InterviewInviteDraft(command,requiredText(body,"toPartyId"),
                            requiredText(body,"topic"),researchInteger(body,"windowStartMillis"),researchInteger(body,"windowEndMillis"),researchInteger(body,"durationMillis"));
                }
                case "ACCEPT" -> {
                    if (body.size()!=5) throw new IllegalArgumentException("接受字段");
                    respond=new edu.cufe.auction.world.WorldRoleSession.InterviewRespondDraft(requiredText(body,"requestId"),true,researchInteger(body,"startMillis"));
                }
                case "DECLINE" -> {
                    if (body.size()!=4) throw new IllegalArgumentException("拒绝字段");
                    respond=new edu.cufe.auction.world.WorldRoleSession.InterviewRespondDraft(requiredText(body,"requestId"),false,-1L);
                }
                default -> throw new IllegalArgumentException("未知预约动作");
            }
            send(exchange,200,mapper.writeValueAsString(host.scheduleInterviewCoordination(session.personId(),observed,command,invite,respond)));
        } catch (WorldWebHost.BusyException busy) { throw busy;
        } catch (IllegalStateException stale) { send(exchange,409,error("INTERVIEW_CHANGED","时点或本人状态已变化，请刷新后核对"));
        } catch (IllegalArgumentException invalid) { send(exchange,400,error("INVALID","当前无法排程此预约动作"));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void fundUnitsAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            var body = jsonBody(exchange, Set.of("revision","requestId","action","amount"));
            String action = requiredText(body,"action");
            boolean cancel = "CANCEL".equals(action);
            if (!Set.of("SUBSCRIBE","REDEEM","CANCEL").contains(action) || cancel == body.has("amount"))
                throw new IllegalArgumentException("基金申请字段不合法");
            java.math.BigDecimal amount = null;
            if (!cancel) {
                amount = edu.cufe.auction.world.OpenFundUnits.parseAmount(
                        edu.cufe.auction.world.OpenFundUnits.Kind.valueOf(action), requiredText(body,"amount"));
            }
            var view = host.applyFundOrder(session.personId(), requiredText(body,"revision"), requiredText(body,"requestId"),action,amount);
            send(exchange, 200, mapper.writeValueAsString(view));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalStateException changed) {
            send(exchange,409,error("FUND_STATE",changed.getMessage()));
        } catch (IllegalArgumentException invalid) {
            send(exchange,400,error("INVALID",invalid.getMessage()));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    /**
     * 本人逐轮访谈投影：只返回本人参与会话；未读完轮次只给投递元数据。
     *
     * @param exchange 请求
     * @param session  已认证人物会话
     * @throws IOException                写回失败
     * @throws WorldWebHost.BusyException 写入队列已满
     */
    private void dialogueMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.dialogueView(session.personId());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * 本人证据投影：只返回本人实际读到的公开标签与共享说明。
     *
     * @param exchange 请求
     * @param session  已认证人物会话
     * @throws IOException                写回失败
     * @throws WorldWebHost.BusyException 写入队列已满
     */
    private void evidenceMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.evidenceView(session.personId());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * 本人消息视图：只返回本人已送达信封、发件结果与合法联系人。
     *
     * @param exchange 请求
     * @param session  已认证人物会话
     * @throws IOException                写回失败
     * @throws WorldWebHost.BusyException 写入队列已满
     */
    private void socialMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.socialView(session.personId());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    // ---------------------------------------------------------------- 工程（18c 第一切片）

    /** 管理端工程视图：选择一家公司，一个只读请求返回同一快照的全部区块。 */
    private static final Set<String> MANUFACTURING_FIELDS = Set.of("expectedPosition", "commandId",
            "taskId", "dueTimeMillis", "durationMillis", "action", "businessId", "resultId", "quantity",
            "unitPrice", "promisedDeliveryAt", "period", "fundSource");

    private void manufacturingView(HttpExchange exchange, String person) throws IOException, WorldWebHost.BusyException {
        try {
            send(exchange, 200, mapper.writeValueAsString(host.personalWebPage(person, PersonalObservations.Page.MANUFACTURING)));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void manufacturingAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, MANUFACTURING_FIELDS);
            String price = requiredText(body, "unitPrice");
            if (!price.matches("[0-9]{1,18}(\\.[0-9]{1,2})?")) {
                throw new IllegalArgumentException("单价须为最多两位小数的非负金额文本");
            }
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleManufacturing(session.personId(), new ManufacturingWeb.Command(frame, requiredText(body, "commandId"),
                    requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "action"),
                    optionalText(body, "businessId"), optionalText(body, "resultId"),
                    researchInteger(body, "quantity"), new java.math.BigDecimal(price),
                    researchInteger(body, "promisedDeliveryAt"), researchInteger(body, "period"),
                    optionalText(body, "fundSource"))),
                    PersonalObservations.Page.MANUFACTURING);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) { send(exchange, 400, error("INVALID", invalid.getMessage())); }
        catch (IllegalStateException invalid) { send(exchange, 409, error("CONFLICT", invalid.getMessage())); }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private static final Set<String> RESEARCH_FIELDS = Set.of("expectedPosition", "commandId",
            "taskId", "dueTimeMillis", "companyId", "action", "projectId", "stage", "meetingId",
            "durationMillis", "materialDeadline", "opensAt", "closesAt", "relatedSeats", "materials");

    private void operationsView(HttpExchange exchange, String person) throws IOException, WorldWebHost.BusyException {
        try {
            send(exchange, 200, mapper.writeValueAsString(host.personalWebPage(person, PersonalObservations.Page.OPERATIONS)));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void disclosedLoan(HttpExchange exchange, boolean apply) throws IOException, WorldWebHost.BusyException {
        JsonNode body = apply ? jsonBody(exchange, Set.of("loanId", "expectedPosition")) : null;
        try {
            if (apply) {
                long position = host.promoteDisclosedLoan(requiredText(body, "loanId"), researchInteger(body, "expectedPosition"));
                send(exchange, 200, mapper.writeValueAsString(Map.of("position", Long.toString(position))));
            } else {
                send(exchange, 200, mapper.writeValueAsString(host.disclosedLoan()));
            }
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) { send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对")); }
        catch (IllegalArgumentException invalid) { send(exchange, 400, error("INVALID", invalid.getMessage())); }
        catch (IllegalStateException invalid) { send(exchange, 409, error("CONFLICT", invalid.getMessage())); }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void personDecisionPause(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        var body=jsonBody(exchange, Set.of("expectedPosition","person","paused"));
        try {
            if (!body.path("paused").isBoolean()) throw new IllegalArgumentException("paused 须为布尔值");
            long position=host.setPersonDecisionPause(new edu.cufe.auction.world.WorldRuntime.PersonPauseRequest(
                    researchInteger(body,"expectedPosition"),requiredText(body,"person"),body.get("paused").booleanValue()));
            send(exchange,200,mapper.writeValueAsString(Map.of("position",Long.toString(position),"paused",body.get("paused").booleanValue())));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (IllegalArgumentException invalid) { send(exchange,400,error("INVALID",invalid.getMessage())); }
        catch (IllegalStateException conflict) { send(exchange,409,error("CONFLICT",conflict.getMessage())); }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void manufacturingUpgrade(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        var body = jsonBody(exchange, Set.of("expectedPosition","stage","batchId","fromVersion","toVersion","companyIds"));
        try {
            var companies = body.path("companyIds");
            if (!companies.isArray()) throw new IllegalArgumentException("请选择制造公司");
            var ids = new java.util.ArrayList<String>();
            for (var id : companies) {
                if (!id.isTextual()) throw new IllegalArgumentException("公司编号必须是文本");
                ids.add(id.textValue());
            }
            var draft = new edu.cufe.auction.world.ManufacturingUpgrade.Draft(requiredText(body,"batchId"),
                    requiredText(body,"fromVersion"),requiredText(body,"toVersion"),ids);
            var stage = edu.cufe.auction.world.ManufacturingUpgrade.Stage.valueOf(requiredText(body,"stage"));
            var view = host.manufacturingUpgrade(new edu.cufe.auction.world.ManufacturingUpgrade.Request(
                    researchInteger(body,"expectedPosition"),stage,draft));
            send(exchange,200,mapper.writeValueAsString(Map.of("position", Long.toString(view.position()),
                    "phase", view.phase(),"blockers",view.blockers(),"draft",view.draft())));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (IllegalArgumentException invalid) { send(exchange,400,error("INVALID",invalid.getMessage())); }
        catch (IllegalStateException conflict) { send(exchange,409,error("CONFLICT",conflict.getMessage())); }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void manufacturingIntake(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "fromVersion", "toVersion", "companyIds", "apply"));
        try {
            if (!body.path("apply").isBoolean() || !body.path("companyIds").isArray())
                throw new IllegalArgumentException("请提供公司列表和是否生效");
            var ids = new java.util.ArrayList<String>();
            for (var value : body.path("companyIds")) {
                if (!value.isTextual()) throw new IllegalArgumentException("公司编号必须是文本");
                ids.add(value.textValue());
            }
            var plan = new edu.cufe.auction.world.ManufacturingIntake.Migration(researchInteger(body, "expectedPosition"),
                    requiredText(body, "fromVersion"), requiredText(body, "toVersion"), ids);
            boolean apply = body.get("apply").booleanValue();
            long position = host.migrateManufacturingIntake(plan, apply);
            send(exchange, 200, mapper.writeValueAsString(Map.of("position", Long.toString(position),
                    "status", apply ? "INTAKE_MIGRATED" : "VALIDATED")));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) { send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对")); }
        catch (IllegalArgumentException invalid) { send(exchange, 400, error("INVALID", invalid.getMessage())); }
        catch (IllegalStateException invalid) { send(exchange, 409, error("CONFLICT", invalid.getMessage())); }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void operationsAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis",
                    "durationMillis", "companyId", "action", "fields"));
            var action = edu.cufe.auction.world.CompanyOperationsRun.Action.valueOf(requiredText(body, "action"));
            var fields = OperationsWeb.fields(body.get("fields"), action);
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleOperations(session.personId(), new OperationsWeb.Command(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "companyId"), action, fields)),
                    PersonalObservations.Page.OPERATIONS);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void resourceAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis",
                    "durationMillis", "companyId", "action", "fields"));
            var request = edu.cufe.auction.world.ResourceDecisionTools.request(new edu.cufe.auction.world.ResourceDecisionTools.Draft(
                    requiredText(body, "action"), body.get("fields")));
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleResource(session.personId(), new OperationsWeb.ResourceCommand(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "companyId"), request)),
                    PersonalObservations.Page.OPERATIONS);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void digitalAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis",
                    "durationMillis", "companyId", "action", "fields"));
            var request = edu.cufe.auction.world.DigitalDecisionTools.request(new edu.cufe.auction.world.DigitalDecisionTools.Draft(
                    requiredText(body, "action"), body.get("fields")));
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleDigital(session.personId(), new OperationsWeb.DigitalCommand(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "companyId"), request)),
                    PersonalObservations.Page.OPERATIONS);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void agedAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis",
                    "durationMillis", "companyId", "action", "fields"));
            var request = edu.cufe.auction.world.AgedDecisionTools.request(new edu.cufe.auction.world.AgedDecisionTools.Draft(
                    requiredText(body, "action"), body.get("fields")));
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleAged(session.personId(), new OperationsWeb.AgedCommand(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "companyId"), request)),
                    PersonalObservations.Page.OPERATIONS);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void hydroAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis",
                    "durationMillis", "companyId", "action", "fields"));
            var request = edu.cufe.auction.world.HydroDecisionTools.request(new edu.cufe.auction.world.HydroDecisionTools.Draft(
                    requiredText(body, "action"), body.get("fields")));
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleHydro(session.personId(), new OperationsWeb.HydroCommand(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    researchInteger(body, "durationMillis"), requiredText(body, "companyId"), request)),
                    PersonalObservations.Page.OPERATIONS);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) { throw new WorldIoFailure(); }
    }

    private void researchView(HttpExchange exchange, String person) throws IOException,
            WorldWebHost.BusyException {
        try {
            send(exchange, 200, mapper.writeValueAsString(host.personalWebPage(person, PersonalObservations.Page.RESEARCH)));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private void researchAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            JsonNode body = jsonBody(exchange, RESEARCH_FIELDS);
            List<String> related = new ArrayList<>();
            JsonNode seats = body.get("relatedSeats");
            if (seats != null && !seats.isNull()) {
                if (!seats.isArray() || seats.size() > 5) throw new IllegalArgumentException("关联席位必须是最多5项的列表");
                for (JsonNode seat : seats) {
                    if (!seat.isTextual() || seat.asText().isBlank()) throw new IllegalArgumentException("关联席位必须为非空文本");
                    related.add(seat.asText());
                }
            }
            List<edu.cufe.auction.world.BoardModel.MaterialRef> materials = new ArrayList<>();
            JsonNode evidence = body.get("materials");
            if (evidence != null && !evidence.isNull()) {
                if (!evidence.isArray() || evidence.size() > 3) throw new IllegalArgumentException("阶段证据必须是最多3项的列表");
                for (JsonNode item : evidence) {
                    if (!item.isObject()) throw new IllegalArgumentException("阶段证据必须是对象");
                    var fields = item.fieldNames();
                    while (fields.hasNext()) {
                        if (!Set.of("materialId", "sourceRef", "version", "asOf").contains(fields.next())) {
                            throw new IllegalArgumentException("阶段证据含未知字段");
                        }
                    }
                    materials.add(new edu.cufe.auction.world.BoardModel.MaterialRef(
                            requiredText(item, "materialId"), requiredText(item, "sourceRef"),
                            researchInteger(item, "version"), researchInteger(item, "asOf")));
                }
            }
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleResearch(session.personId(), new ResearchWeb.Command(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"),
                    researchInteger(body, "dueTimeMillis"), requiredText(body, "companyId"),
                    requiredText(body, "action"), optionalText(body, "projectId"), optionalText(body, "stage"),
                    optionalText(body, "meetingId"), boundedLong(body, "durationMillis", 0L, 0L, Long.MAX_VALUE),
                    boundedLong(body, "materialDeadline", 0L, 0L, Long.MAX_VALUE),
                    boundedLong(body, "opensAt", 0L, 0L, Long.MAX_VALUE),
                    boundedLong(body, "closesAt", 0L, 0L, Long.MAX_VALUE), related, materials)),
                    PersonalObservations.Page.RESEARCH);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (IllegalStateException invalid) {
            send(exchange, 409, error("CONFLICT", invalid.getMessage()));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode atFrame(JsonNode body, long frame) {
        return ((com.fasterxml.jackson.databind.node.ObjectNode) body).deepCopy().put("expectedPosition", Long.toString(frame));
    }

    private void sendPositionMismatch(HttpExchange exchange, WorldWebHost.PositionMismatch mismatch) throws IOException {
        if (mismatch.position() < 0) {
            send(exchange, 409, error("POSITION_MISMATCH", "本人资料已变化，请刷新后核对"));
        } else {
            send(exchange, 409, mapper.writeValueAsString(Map.of("error", "POSITION_MISMATCH",
                    "message", "记录已变化，请刷新", "position", Long.toString(mismatch.position()))));
        }
    }

    private static long researchInteger(JsonNode body, String field) {
        Long value = strictLong(body.get(field));
        if (value == null || value < 0) throw new IllegalArgumentException(field + " 必须是非负规范整数");
        return value;
    }

    private void engineeringAdmin(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        JsonNode body = jsonBody(exchange, ENGINEERING_COMPANY_FIELDS);
        JsonNode company = body.get("companyId");
        if (company == null || !company.isTextual()) {
            send(exchange, 400, error("INVALID", "companyId 必须是字符串；空串表示按候选取首个"));
            return;
        }
        Object view;
        try {
            view = host.engineeringView(company.textValue());
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "没有这家公司" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 个人工程视图：actor 只由会话人物决定。 */
    private void engineeringMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.personalWebPage(session.personId(), PersonalObservations.Page.ENGINEERING);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 个人工程动作：解析严格字段，岗位与状态由宿主在同一次世界读取里核对。 */
    private void engineeringAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        JsonNode body;
        long expected;
        try {
            body = jsonBody(exchange, ENGINEERING_ACTION_FIELDS);
            expected = researchInteger(body, "expectedPosition");
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        }
        Object view;
        try {
            view = host.personalWebCommand(session.personId(), expected,
                    frame -> host.scheduleEngineering(session.personId(), engineeringCommand(atFrame(body, frame), host.roleArgumentsEnabled())),
                    PersonalObservations.Page.ENGINEERING);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            sendPositionMismatch(exchange, mismatch);
            return;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    private void issuerDividend(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            var common = Set.of("expectedPosition", "commandId", "taskId", "dueTimeMillis", "companyId", "tool", "meetingId");
            var agenda = Set.of("materialDeadline", "opensAt", "closesAt");
            var terms = Set.of("schemeId", "perShare", "recordAt", "exAt", "payAt");
            var fields = new java.util.HashSet<>(common);
            fields.addAll(agenda);
            fields.addAll(terms);
            var amendmentFields = Set.of("schemeId", "expectedVersion", "operation", "reason");
            fields.addAll(amendmentFields);
            JsonNode body = jsonBody(exchange, fields);
            String tool = requiredText(body, "tool");
            boolean amendment = RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND.equals(tool);
            String operation = amendment ? requiredText(body, "operation") : "";
            var extras = switch (tool) {
                case RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND -> amendmentFields;
                case "issuer.dividend.propose" -> terms;
                case "issuer.dividend.convene" -> agenda;
                case "issuer.dividend.authorize" -> Set.<String>of();
                default -> throw new IllegalArgumentException("未知分红董事动作");
            };
            var required = new java.util.HashSet<>(common);
            required.addAll(extras);
            boolean replacement = amendment && "REPLACE".equals(operation);
            if (replacement) required.addAll(terms);
            else if (amendment && !"CANCEL".equals(operation)) throw new IllegalArgumentException("更正动作须为 CANCEL 或 REPLACE");
            if (body.size() != required.size() || !required.stream().allMatch(body::hasNonNull)) {
                throw new IllegalArgumentException("字段与该分红董事动作不符");
            }
            boolean propose = terms.equals(extras) || replacement, convene = agenda.equals(extras);
            var perShare = propose ? new java.math.BigDecimal(moneyText(body, "perShare")) : null;
            if (propose && perShare.signum() <= 0) throw new IllegalArgumentException("每股股息须为正");
            Object result = host.personalWebCommand(session.personId(), researchInteger(body, "expectedPosition"),
                    frame -> host.scheduleIssuerDividend(session.personId(), new WorldWebHost.IssuerDividendCommand(frame,
                    requiredText(body, "commandId"), requiredText(body, "taskId"), researchInteger(body, "dueTimeMillis"),
                    requiredText(body, "companyId"), tool, requiredText(body, "meetingId"),
                    convene ? researchInteger(body, "materialDeadline") : 0, convene ? researchInteger(body, "opensAt") : 0,
                    convene ? researchInteger(body, "closesAt") : 0, propose || amendment ? requiredText(body, "schemeId") : "",
                    perShare, propose ? researchInteger(body, "recordAt") : 0, propose ? researchInteger(body, "exAt") : 0,
                    propose ? researchInteger(body, "payAt") : 0, operation,
                    amendment ? amendmentVersion(body) : 0, amendment ? requiredText(body, "reason") : "")),
                    PersonalObservations.Page.ENGINEERING);
            send(exchange, 200, mapper.writeValueAsString(result));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            send(exchange, 409, error("POSITION_MISMATCH", "记录已变化，请刷新后重新核对"));
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage()));
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    private int amendmentVersion(JsonNode body) {
        long version = researchInteger(body, "expectedVersion");
        if (version < 1 || version > Integer.MAX_VALUE) throw new IllegalArgumentException("方案版本须为有效正整数");
        return (int) version;
    }

    private WorldWebHost.EngineeringCommand engineeringCommand(JsonNode body, boolean explicitFields) {
        Long expected = strictLong(body.get("expectedPosition"));
        Long due = strictLong(body.get("dueTimeMillis"));
        if (expected == null || expected < 0) {
            throw new IllegalArgumentException("expectedPosition 必须是规范整数");
        }
        if (due == null || due < 0) {
            throw new IllegalArgumentException("dueTimeMillis 必须是规范整数");
        }
        String commandId = requiredText(body, "commandId");
        String taskId = requiredText(body, "taskId");
        String companyId = requiredText(body, "companyId");
        String tool = requiredText(body, "tool");
        String amount = moneyText(body, "amount");
        String labor = moneyText(body, "laborLimit");
        String procurement = moneyText(body, "procurementLimit");
        int tranche = (int) boundedLong(body, "trancheIndex", 0L, 0L, Integer.MAX_VALUE);
        long units = boundedLong(body, "units", 0L, 0L, Long.MAX_VALUE / 2);
        long docVersion = boundedLong(body, "docVersion", 1L, 1L, Long.MAX_VALUE / 2);
        if (explicitFields && "board.proposeBudget".equals(tool) && !body.hasNonNull("period")) {
            throw new IllegalArgumentException("预算期间 period 必须填写，可明确填写 0");
        }
        long period = boundedLong(body, "period", 0L, 0L, Long.MAX_VALUE / 2);
        long effectiveAt = boundedLong(body, "effectiveAt", 0L, 0L, Long.MAX_VALUE / 2);
        long endsAt = boundedLong(body, "endsAt", 0L, 0L, Long.MAX_VALUE / 2);
        long materialDeadline = boundedLong(body, "materialDeadline", 0L, 0L, Long.MAX_VALUE / 2);
        long opensAt = boundedLong(body, "opensAt", 0L, 0L, Long.MAX_VALUE / 2);
        long closesAt = boundedLong(body, "closesAt", 0L, 0L, Long.MAX_VALUE / 2);
        Long duration = body.hasNonNull("durationMillis")
                ? Long.valueOf(boundedLong(body, "durationMillis", 0L, 0L, Long.MAX_VALUE / 2))
                : null;
        boolean recused = false;
        JsonNode recuseNode = body.get("recused");
        if (recuseNode != null && !recuseNode.isNull()) {
            if (!recuseNode.isBoolean()) {
                throw new IllegalArgumentException("recused 必须是布尔值");
            }
            recused = recuseNode.booleanValue();
        }
        return new WorldWebHost.EngineeringCommand(expected, commandId, taskId, due, companyId,
                tool, optionalText(body, "contractId", ""), optionalText(body, "workId", ""),
                tranche, units, amount, optionalText(body, "purpose", ""),
                optionalText(body, "authorizationRef", ""), optionalText(body, "meetingId", ""),
                optionalText(body, "materialId", ""), optionalText(body, "docId", ""),
                docVersion, optionalText(body, "vote", ""), recused,
                optionalText(body, "appointmentId", ""),
                optionalText(body, "appointPersonId", ""),
                optionalText(body, "appointRole", ""), optionalText(body, "appointAction", ""),
                effectiveAt, endsAt, optionalText(body, "waiverId", ""),
                optionalText(body, "customerPartyId", ""), labor, procurement, period,
                materialDeadline, opensAt, closesAt, duration,
                optionalText(body, "draftId", ""),
                boundedLong(body, "draftVersion", 0L, 0L, Long.MAX_VALUE / 2),
                optionalText(body, "publisherPersonId", ""),
                boundedLong(body, "expiresAt", 0L, 0L, Long.MAX_VALUE / 2),
                optionalText(body, "authorizationId", ""),
                optionalText(body, "note", ""),
                periodicMetricInputs(body));
    }

    /** 周期评分输入：严格数组；维度/证据必填，分数保留原字符串交给运行层校验精度。 */
    private static List<WorldWebHost.PeriodicMetricInput> periodicMetricInputs(JsonNode body) {
        JsonNode node = body.get("metrics");
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("metrics 必须是数组");
        }
        List<WorldWebHost.PeriodicMetricInput> metrics = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("metrics 的每一项必须是对象");
            }
            JsonNode dimension = item.get("dimension");
            JsonNode score = item.get("score");
            JsonNode sourceRef = item.get("sourceRef");
            if (dimension == null || !dimension.isTextual() || dimension.textValue().isBlank()) {
                throw new IllegalArgumentException("评分维度不能为空");
            }
            String scoreText;
            if (score == null || score.isNull()) {
                throw new IllegalArgumentException("评分分数不能为空");
            } else if (score.isTextual()) {
                scoreText = score.textValue();
            } else if (score.isNumber()) {
                scoreText = score.asText();
            } else {
                throw new IllegalArgumentException("评分分数必须是数字");
            }
            if (scoreText.isBlank()) {
                throw new IllegalArgumentException("评分分数不能为空");
            }
            if (sourceRef == null || !sourceRef.isTextual()
                    || sourceRef.textValue().isBlank()) {
                throw new IllegalArgumentException("评分证据引用不能为空");
            }
            metrics.add(new WorldWebHost.PeriodicMetricInput(dimension.textValue(), scoreText,
                    sourceRef.textValue()));
        }
        return List.copyOf(metrics);
    }

    /** 在已登录人物的可见资料范围内检索、翻页。 */
    private void personalLibrary(HttpExchange exchange, WebSessions.Session session) throws IOException, WorldWebHost.BusyException {
        try {
            var params = new java.util.HashMap<String,String>();
            String raw = exchange.getRequestURI().getRawQuery();
            if (raw != null && !raw.isEmpty()) for (String part : raw.split("&",-1)) {
                int equals = part.indexOf('=');
                if (equals <= 0) throw new IllegalArgumentException("资料查询参数无效");
                String name = part.substring(0,equals);
                if (!Set.of("q","token","after").contains(name) || params.putIfAbsent(name,
                        java.net.URLDecoder.decode(part.substring(equals+1),StandardCharsets.UTF_8))!=null)
                    throw new IllegalArgumentException("资料查询参数不合法");
            }
            var result = host.personalLibrary(session.personId(),params.getOrDefault("q",""),params.get("token"),params.get("after"));
            send(exchange,200,mapper.writeValueAsString(result));
        } catch (IllegalArgumentException invalid) {
            send(exchange,400,error("INVALID",invalid.getMessage()));
        } catch (WorldWebHost.BusyException busy) { throw busy; }
        catch (Exception failure) { throw new WorldIoFailure(); }
    }

    /** 个人阅读排程：阅读者取会话；到期后由信息模块复核正文受众与已读完成。 */
    private void readAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        JsonNode body;
        long expected;
        try {
            body = jsonBody(exchange, READ_FIELDS);
            expected = researchInteger(body, "expectedPosition");
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        }
        Object view;
        try {
            view = host.personalWebCommand(session.personId(), expected,
                    frame -> host.scheduleReading(session.personId(), readCommand(atFrame(body, frame))),
                    PersonalObservations.Page.GROUPS, PersonalObservations.Page.ENGINEERING, PersonalObservations.Page.NEWSLETTERS);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            sendPositionMismatch(exchange, mismatch);
            return;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 本人群组页：只返回本人有权限的群、邀请、帖子与公开目录。 */
    private void groupsMe(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.personalWebPage(session.personId(), PersonalObservations.Page.GROUPS);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 群组动作：人物只取会话；解析失败 400，越权由世界统一拒绝。 */
    private void groupAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        JsonNode body;
        long expected;
        try {
            body = jsonBody(exchange, GROUP_FIELDS);
            expected = researchInteger(body, "expectedPosition");
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        }
        Object view;
        try {
            view = host.personalWebCommand(session.personId(), expected,
                    frame -> host.groupAction(session.personId(), groupCommand(atFrame(body, frame), host.roleArgumentsEnabled())),
                    PersonalObservations.Page.GROUPS);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (WorldWebHost.PositionMismatch mismatch) {
            sendPositionMismatch(exchange, mismatch);
            return;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * 上帝银行审计：与本人视图同一写者线程、同一快照派生，只读。
     *
     * <p>不接收任何请求体或查询参数，因此没有可改的 owner/金额；银行未启用时返回
     * {@code available=false} 与原因，不返回伪造零余额。</p>
     */
    private void bankAudit(HttpExchange exchange) throws IOException, WorldWebHost.BusyException {
        Object view;
        try {
            view = host.bankAuditView();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /** 本人银行视图：人物只取自服务端会话，body/查询参数一律不接受。 */
    private void bankMe(HttpExchange exchange, WebSessions.Session session) throws IOException,
            WorldWebHost.BusyException {
        String personId = session.personId();
        if (personId == null || personId.isBlank()) {
            send(exchange, 403, error("FORBIDDEN", "当前会话没有绑定人物"));
            return;
        }
        Object view;
        try {
            view = host.bankPersonView(personId);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            send(exchange, 404, error("PERSON_NOT_VISIBLE", "该人物在当前世界不可见"));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    /**
     * 本人银行动作：只接受业务字段，人物取会话；排程后由世界在到期时真实执行。
     */
    private void bankAction(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        String personId = session.personId();
        if (personId == null || personId.isBlank()) {
            send(exchange, 403, error("FORBIDDEN", "当前会话没有绑定人物"));
            return;
        }
        WorldWebHost.BankActionCommand command;
        try {
            JsonNode body = jsonBody(exchange, BANK_ACTION_FIELDS);
            Long rateU = strictLong(body.get("rateU"));
            Long tenor = strictLong(body.get("tenorMs"));
            Long work = strictLong(body.get("workMillis"));
            command = new WorldWebHost.BankActionCommand(
                    requiredText(body, "commandId"), requiredText(body, "taskId"),
                    requiredText(body, "kind"),
                    optionalText(body, "organizationPartyId"),
                    optionalText(body, "amount"),
                    rateU == null ? 0L : rateU,
                    tenor == null ? 0L : tenor,
                    optionalText(body, "purpose"),
                    optionalText(body, "sourceToken"),
                    optionalText(body, "payeeToken"),
                    optionalText(body, "loanId"),
                    work == null ? 0L : work);
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("INVALID", invalid.getMessage() == null
                    ? "请求参数不合法" : invalid.getMessage()));
            return;
        }
        WorldWebHost.BankActionReceipt receipt;
        try {
            receipt = host.bankPersonAction(personId, command);
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException invalid) {
            send(exchange, 400, error("REJECTED", invalid.getMessage() == null
                    ? "动作不成立" : invalid.getMessage()));
            return;
        } catch (IllegalStateException conflict) {
            send(exchange, 409, error("CONFLICT", conflict.getMessage() == null
                    ? "当前世界状态不允许该动作" : conflict.getMessage()));
            return;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(receipt));
    }

    /** 可选文本字段：缺失或 null 视为空串，非文本直接拒绝。 */
    private static String optionalText(JsonNode body, String name) {
        JsonNode node = body.get(name);
        if (node == null || node.isNull()) {
            return "";
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException(name + " 必须是文本");
        }
        return node.textValue();
    }

    /** 上帝群组审计：含成员段、邀请、帖子版本、呈现帧与报告细分原因。 */
    private void groupsAudit(HttpExchange exchange) throws IOException,
            WorldWebHost.BusyException {
        Object view;
        try {
            view = host.groupAudit();
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
        send(exchange, 200, mapper.writeValueAsString(view));
    }

    private WorldWebHost.GroupActionRequest groupCommand(JsonNode body, boolean explicitFields) {
        Long expected = strictLong(body.get("expectedPosition"));
        Long due = strictLong(body.get("dueTimeMillis"));
        Long basedOn = strictLong(body.get("basedOnVersion"));
        if (expected == null || expected < 0) {
            throw new IllegalArgumentException("expectedPosition 必须是规范整数");
        }
        if (due == null || due < 0) {
            throw new IllegalArgumentException("dueTimeMillis 必须是规范整数");
        }
        String action = body.path("action").asText();
        if (explicitFields && "RESPOND".equals(action) && !body.hasNonNull("accept")) {
            throw new IllegalArgumentException("请通过 accept 明确接受或拒绝邀请");
        }
        JsonNode accept = body.get("accept");
        if (accept != null && !accept.isNull() && !accept.isBoolean()) {
            throw new IllegalArgumentException("accept 必须是布尔值");
        }
        List<WorldWebHost.GroupRef> cites = new ArrayList<>();
        JsonNode node = body.get("cites");
        if (explicitFields && node != null && node.isNull()
                && Set.of("POST", "CORRECTION", "PLATFORM_POST", "PLATFORM_CORRECTION").contains(action)) {
            throw new IllegalArgumentException("cites 必须是数组；没有引用时可省略或填 []");
        }
        if (node != null && !node.isNull()) {
            if (!node.isArray()) {
                throw new IllegalArgumentException("cites 必须是数组");
            }
            for (JsonNode cite : node) {
                Long version = strictLong(cite.get("version"));
                if (version == null || version < 1) {
                    throw new IllegalArgumentException("引用版本必须从 1 开始");
                }
                cites.add(new WorldWebHost.GroupRef(requiredText(cite, "docId"), version));
            }
        }
        return new WorldWebHost.GroupActionRequest(expected,
                requiredText(body, "commandId"), requiredText(body, "taskId"), due,
                requiredText(body, "action"), optionalText(body, "groupId", ""),
                optionalText(body, "inviteePartyId", ""), optionalText(body, "inviteId", ""),
                accept != null && accept.asBoolean(false), optionalText(body, "docId", ""),
                basedOn == null ? 0L : basedOn, optionalText(body, "title", ""),
                optionalText(body, "body", ""), List.copyOf(cites));
    }

    private WorldWebHost.ReadingCommand readCommand(JsonNode body) {
        Long expected = strictLong(body.get("expectedPosition"));
        Long due = strictLong(body.get("dueTimeMillis"));
        Long version = strictLong(body.get("version"));
        if (expected == null || expected < 0) {
            throw new IllegalArgumentException("expectedPosition 必须是规范整数");
        }
        if (due == null || due < 0) {
            throw new IllegalArgumentException("dueTimeMillis 必须是规范整数");
        }
        if (version == null || version < 1) {
            throw new IllegalArgumentException("version 必须是从 1 开始的整数");
        }
        return new WorldWebHost.ReadingCommand(expected, requiredText(body, "commandId"),
                requiredText(body, "taskId"), due, requiredText(body, "docId"), version);
    }

    private static String requiredText(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            throw new IllegalArgumentException(field + " 必须是非空字符串");
        }
        return node.textValue();
    }

    private static String optionalText(JsonNode body, String field, String fallback) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException(field + " 必须是字符串");
        }
        return node.textValue();
    }

    private static String moneyText(JsonNode body, String field) {
        String value = optionalText(body, field, "");
        if (value.isEmpty()) {
            return value;
        }
        if (!MONEY_TEXT.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " 必须是最多两位小数的规范十进制");
        }
        return value;
    }

    private static long boundedLong(JsonNode body, String field, long fallback, long min,
            long max) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return fallback;
        }
        Long value = strictLong(node);
        if (value == null || value < min || value > max) {
            throw new IllegalArgumentException(field + " 必须是范围内的规范整数");
        }
        return value;
    }

    private void personView(HttpExchange exchange, WebSessions.Session session)
            throws IOException, WorldWebHost.BusyException {
        try {
            WorldWebHost.PersonPage page;
            if ("POST".equals(exchange.getRequestMethod())) {
                JsonNode chart = jsonBody(exchange, MARKET_HISTORY_FIELDS);
                if (!chart.path("symbol").isTextual() || !chart.path("period").isTextual()) {
                    send(exchange, 400, error("INVALID", "请选择本人可见的证券及行情周期"));
                    return;
                }
                page = host.personPage(session.personId(), chart.get("symbol").textValue(), chart.get("period").textValue());
            } else page = host.personPage(session.personId());
            RoleView view = page.view();
            List<Map<String, Object>> accounts = new ArrayList<>();
            for (RoleView.Account account : view.accounts()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("accountId", account.accountId());
                row.put("kind", account.kind().name());
                row.put("ownerId", account.ownerId());
                row.put("cash", plain(account.cash()));
                row.put("frozenCash", plain(account.frozenCash()));
                row.put("availableCash", plain(account.availableCash()));
                if (account.settlement() != null) row.put("settlement",OwnerBankValuationWeb.settlement(account.settlement()));
                accounts.add(row);
            }
            List<Map<String, Object>> holdings = new ArrayList<>();
            for (RoleView.Holding holding : view.holdings()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("accountId", holding.accountId());
                row.put("symbol", holding.symbol());
                row.put("quantity", Long.toString(holding.quantity()));
                row.put("frozen", Long.toString(holding.frozen()));
                row.put("available", Long.toString(holding.available()));
                row.putAll(page.holdingWeights().getOrDefault(holding, Map.of()));
                holdings.add(row);
            }
            List<Map<String, Object>> market = new ArrayList<>();
            for (RoleView.Market row : view.market()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("symbol", row.symbol());
                // 成交价与参考价分开：无成交时 lastPrice 保持 null，绝不用参考价冒充
                entry.put("lastPrice", plain(row.lastPrice()));
                entry.put("lastTradeQuantity", Long.toString(row.lastTradeQuantity()));
                entry.put("lastTradeAtMillis", Long.toString(row.lastTradeAtMillis()));
                entry.put("bestBid", plain(row.bestBid()));
                entry.put("bestAsk", plain(row.bestAsk()));
                if (row.bestBidQuantity() != null) { entry.put("bestBidQuantity",row.bestBidQuantity()); entry.put("bestAskQuantity",row.bestAskQuantity()); }
                if (row.priceBand() != null) entry.put("priceBand", row.priceBand());
                if (row.issuerResolution() != null) entry.put("issuerResolution", row.issuerResolution());
                if (page.marketClosed() != null) {
                    String status = row.issuerResolution() != null && row.issuerResolution().openedAtMillis() != null
                            ? edu.cufe.auction.world.IssuerResolution.HALTED
                            : edu.cufe.auction.world.MarketSessions.status(row.symbol(), view.timeMillis(), page.marketClosed());
                    entry.put("sessionStatus", status);
                }
                ValuationModel.Price reference = row.reference();
                entry.put("referencePrice", reference == null ? null : plain(reference.price()));
                entry.put("referenceSource", reference == null ? null : reference.source().name());
                entry.put("referenceAtMillis", reference == null
                        || reference.asOfMillis() < 0 ? null : Long.toString(reference.asOfMillis()));
                entry.put("referenceAgeMillis", reference == null
                        || reference.ageMillis() < 0 ? null : Long.toString(reference.ageMillis()));
                market.add(entry);
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("personPartyId", view.personPartyId());
            response.put("displayName", page.displayName());
            if (page.decisionPaused()!=null) response.put("decisionPaused",page.decisionPaused());
            if (!page.fundUnits().isEmpty()) response.put("fundUnits",page.fundUnits());
            response.put("timeMillis", Long.toString(view.timeMillis()));
            response.put("tools", view.tools());
            response.put("accounts", accounts);
            if (view.portfolios() != null && !view.portfolios().isEmpty()) response.put("portfolios", view.portfolios());
            if (!page.portfolioReturns().isEmpty()) response.put("portfolioReturns", page.portfolioReturns());
            response.put("holdings", holdings);
            response.put("market", market);
            if (page.publicMarketBars() != null) response.put("publicMarketBars", page.publicMarketBars());
            response.put("appointments", view.appointments().size());
            if (page.media() != null && !view.appointments().isEmpty()) response.put("activeAppointments", view.appointments().stream().map(a -> Map.of(
                    "organization", a.organizationPartyId(), "role", a.role().name(),
                    "startsAt", Long.toString(a.startsAt()), "endsAt", Long.toString(a.endsAt()))).toList());
            response.put("catalog", view.catalog().size());
            response.put("readings", view.readings().size());
            response.put("observations", view.observations().size());
            response.put("permissions", view.permissions().size());
            if (!page.publicReports().isEmpty()) response.put("publicReports", page.publicReports());
            if (!page.personalResearch().isEmpty()) response.put("personalResearch", page.personalResearch());
            if (page.personalWealth() != null) response.put("personalWealth",page.personalWealth());
            if (!page.businessRelations().isEmpty()) response.put("businessRelations", page.businessRelations());
            if (page.media() != null) response.put("media", page.media());
            exchange.getResponseHeaders().set("X-World-Run-Id",
                    java.net.URLEncoder.encode(host.runId(), StandardCharsets.UTF_8).replace("+", "%20"));
            String personMode = personActionMode();
            if (personMode != null) {
                exchange.getResponseHeaders().set("X-Person-Action-Mode", personMode);
                boolean available = "READ_ONLY".equals(personMode) && launcher != null
                        && host.runIdentity().parentRunId().isEmpty();
                exchange.getResponseHeaders().set("X-Person-Takeover-Available", Boolean.toString(available));
            }
            send(exchange, 200, mapper.writeValueAsString(response));
        } catch (WorldWebHost.BusyException busy) {
            throw busy;
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new WorldIoFailure();
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 世界读写失败（对外固定 503）。 */
    private static final class WorldIoFailure extends RuntimeException {
        WorldIoFailure() {
            super("WORLD_IO");
        }
    }

    private static String error(String code, String message) {
        return "{\"error\":\"" + code + "\",\"message\":\"" + escape(message) + "\"}";
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String plain(java.math.BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    /**
     * 严格解析长整数：只接受规范十进制字符串或严格 JSON 整数；浮点、指数、越界一律 null。
     */
    private static Long strictLong(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            String text = node.textValue();
            if (!text.matches("-?(0|[1-9][0-9]*)")) {
                return null;
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException overflow) {
                return null;
            }
        }
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            return node.longValue();
        }
        return null;
    }

    private JsonNode jsonBody(HttpExchange exchange, Set<String> allowed) throws IOException {
        requireJsonType(exchange);
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length) > MAX_BODY_BYTES) {
                    send(exchange, 413, error("BODY_TOO_LARGE", "请求体过大"));
                    throw new StopHandling();
                }
            } catch (NumberFormatException malformed) {
                send(exchange, 400, error("INVALID", "请求头不合法"));
                throw new StopHandling();
            }
        }
        byte[] body = readBounded(exchange.getRequestBody());
        if (body == null) {
            send(exchange, 413, error("BODY_TOO_LARGE", "请求体过大"));
            throw new StopHandling();
        }
        JsonNode parsed;
        try {
            parsed = STRICT.readTree(body);
        } catch (IOException malformed) {
            send(exchange, 400, error("INVALID", "请求体不是合法 JSON"));
            throw new StopHandling();
        }
        if (parsed == null || !parsed.isObject()) {
            send(exchange, 400, error("INVALID", "请求体必须是 JSON 对象"));
            throw new StopHandling();
        }
        var names = parsed.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!allowed.contains(field)) {
                send(exchange, 400, error("INVALID", "存在未知字段：" + field));
                throw new StopHandling();
            }
        }
        return parsed;
    }

    /** Content-Type 必须是 application/json，可带 charset 参数；其它一律 415。 */
    private void requireJsonType(HttpExchange exchange) throws IOException {
        String raw = exchange.getRequestHeaders().getFirst("Content-Type");
        boolean ok = raw != null;
        if (ok) {
            String[] parts = raw.split(";");
            ok = parts[0].trim().equalsIgnoreCase("application/json");
            for (int index = 1; ok && index < parts.length; index++) {
                String parameter = parts[index].trim().toLowerCase(Locale.ROOT);
                ok = parameter.startsWith("charset=");
            }
        }
        if (!ok) {
            send(exchange, 415, error("UNSUPPORTED_MEDIA_TYPE", "只接受 application/json"));
            throw new StopHandling();
        }
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        return readBounded(input, MAX_BODY_BYTES);
    }

    /** 按指定上限读取请求体；超过上限返回 null（由调用方明确回 413）。 */
    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int total = 0;
        try (input) {
            while (true) {
                int read = input.read(buffer);
                if (read < 0) {
                    break;
                }
                total += read;
                if (total > limit) {
                    return null;
                }
                output.write(buffer, 0, read);
            }
        }
        return output.toByteArray();
    }

    private String tokenOf(HttpExchange exchange) {
        List<String> headers = exchange.getRequestHeaders().get("Cookie");
        if (headers == null) {
            return null;
        }
        for (String header : headers) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith(cookieName + "=")) {
                    return trimmed.substring(cookieName.length() + 1);
                }
            }
        }
        return null;
    }

    private void setCookie(HttpExchange exchange, String token) {
        exchange.getResponseHeaders().add("Set-Cookie",
                cookieName + "=" + token + "; HttpOnly; SameSite=Strict; Path=/");
    }

    private String newBootstrap() {
        byte[] material = new byte[24];
        random.nextBytes(material);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(material);
    }

    private boolean serveStatic(HttpExchange exchange, String path) throws IOException {
        String name = switch (path) {
            case "/", "/index.html" -> "index.html";
            case "/app.js" -> "app.js";
            case "/interview-coordination.js" -> "interview-coordination.js";
            case "/person-takeover.js" -> "person-takeover.js";
            case "/person-orders.js" -> "person-orders.js";
            case "/named-labor.js" -> "named-labor.js";
            case "/ops-mandates.js" -> "ops-mandates.js";
            case "/property-identity.js" -> "property-identity.js";
            case "/newsletters.js" -> "newsletters.js";
            case "/person-library.js" -> "person-library.js";
            case "/groups.js" -> "groups.js";
            case "/research.js" -> "research.js";
            case "/operations.js" -> "operations.js";
            case "/manufacturing.js" -> "manufacturing.js";
            case "/style.css" -> "style.css";
            case "/world-home.js" -> "world-home.js";
            case "/market-chart.js" -> "market-chart.js";
            case "/world-exposure.js" -> "world-exposure.js";
            case "/world-home.css" -> "world-home.css";
            default -> null;
        };
        if (name == null) {
            return false;
        }
        byte[] bytes = staticDir == null ? classpathResource(name) : fileResource(name);
        if (bytes == null) {
            return false;
        }
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".css") ? "text/css; charset=utf-8"
                : "application/javascript; charset=utf-8";
        exchange.getResponseHeaders().set("Content-Type", type);
        securityHeaders(exchange);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
        return true;
    }

    /** 打包形态：只读取 classpath 上 /web/ 下的白名单文件。 */
    private static byte[] classpathResource(String name) throws IOException {
        try (InputStream input = WorldWebServer.class.getResourceAsStream("/web/" + name)) {
            return input == null ? null : input.readAllBytes();
        }
    }

    /** 测试形态：只读取给定目录下的白名单文件，拒绝路径穿越。 */
    private byte[] fileResource(String name) throws IOException {
        Path root = staticDir.toAbsolutePath().normalize();
        Path file = root.resolve(name).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }
        return Files.readAllBytes(file);
    }

    private void securityHeaders(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Content-Security-Policy", CONTENT_SECURITY_POLICY);
    }

    private void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        securityHeaders(exchange);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /** 已发送响应后终止当前处理。 */
    private static final class StopHandling extends RuntimeException {
        StopHandling() {
            super("STOP");
        }
    }
}
