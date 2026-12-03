package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/** 两种家庭开局的工作、生活合同和本人可择付的服务报价。金额按模拟元计。 */
final class HouseholdLife {
    static final String PAY = "household.pay";
    static final String SERVICES = "RESIDENT-SERVICES";
    static final String OPERATOR = "resident-services";
    static final long DAY = 86_400_000L;
    private static final long HOUR = 3_600_000L;
    private static final long WEEK = 7 * DAY;
    private static final long MONTH = 30 * DAY;
    private static final long INSURANCE_PERIOD = 28 * DAY;
    private static final String PREFIX = "resident-life:";
    private record Job(String name, String household, String goal, int wageWeight, int costWeight,
                       int reserveWeeks, int investmentMonths, String riskPreference) {}
    private static final List<Job> JOBS = List.of(
            new Job("设备维护员","与伴侣共同照料旧居","分段维修旧房",13,11,8,24,"修缮可能提前，先留应急款；长期余款可接受价格波动，关心企业经营现金。"),
            new Job("社区护理员","租住住房并照料长辈","换租押金与首期租金",9,12,12,6,"家人照护和搬家要用活钱，临近用款时难以承担亏损。"),
            new Job("课程助教","独立居住并在职进修","进修学费和教材",8,7,6,18,"保留学费，余款承受适度波动，关注已有资产是否过度集中。"),
            new Job("配送员","承担两代人的日常交通","更换通勤工具",8,10,8,12,"通勤工具停用会影响家庭收入，看重在需要时能否及时取款。"),
            new Job("照明技师","抚养一名在校儿童","孩子的兴趣课",12,12,10,36,"孩子的近期费用优先，长期积蓄可承受暂时下跌，重视长期盈利。"),
            new Job("制图员","与伴侣共同偿付生活开支","家用设备检修",14,9,4,48,"有两人分担预算，对闲置余款的波动容忍度较高，也关心长期经营风险。"),
            new Job("采购文员","与亲属合住","探亲旅行",10,8,4,24,"出行日期可以协商，能承受适度波动，愿意比较不同行业的经营情况。"),
            new Job("社区餐饮厨师","独立经营家庭预算","添置厨具",10,9,6,12,"添置厨具要能按期付款，倾向经营和价格容易理解的资产。"));
    private HouseholdLife() {}

    record Bill(String id, String description, BigDecimal amount, long expiresAt) {}
    record Obligation(String id, String purpose, String owner, String from, String to,
                      BigDecimal amount, long due) {}

    static int number(int count, String person) {
        return count==0 ? 0 : HouseholdMarketOpening.indexOf(person,count);
    }

    private static Job job(int number) { return JOBS.get((number-1) % JOBS.size()); }

    private static String occupation(int n) {
        return switch (n) {
            case 4 -> "调查记者";
            case 5 -> "调查编辑";
            case 6 -> "基金研究员";
            case 7 -> "基金投资经理";
            case 8 -> "基金风控";
            case 9 -> "基金交易员";
            case 10 -> "资源公司董事";
            case 11 -> "水电公司董事";
            case 12 -> "制造业公司董事";
            default -> job(n).name();
        };
    }

    // 按累计权重截取到分，所有家庭恰好分完同一部门每周预算。
    private static BigDecimal share(int count, int number, boolean income) {
        long total=0, before=0;
        for (int i=1; i<=count; i++) {
            int weight=income ? job(i).wageWeight() : job(i).costWeight();
            if (i<number) before+=weight;
            total+=weight;
        }
        int own=income ? job(number).wageWeight() : job(number).costWeight();
        long cents=income ? 6_800_000L : 6_300_000L;
        return BigDecimal.valueOf((before+own)*cents/total-before*cents/total,2);
    }

    static BigDecimal essentialBill(int count, int number) { return share(count,number,false); }

    private static long offset(int n, boolean income) {
        return (income ? (n+2)%7 : (n+4)%7)*DAY + (income ? 8 : 17)*HOUR + n*1000L;
    }

    static Obligation nextObligation(int count, long after, long through, Set<String> used) {
        if (count==0 || through<=after) return null;
        // 所有例行扣付都在每日两个短窗口内，普通行情帧不用遍历家庭。
        long day=after/DAY;
        if (day==through/DAY && (through%DAY<8*HOUR || after%DAY>=17*HOUR+count*1000L
                || (after%DAY>=8*HOUR+count*1000L && through%DAY<12*HOUR)
                || (after%DAY>=12*HOUR+count*1000L && through%DAY<17*HOUR))) return null;
        long week=after/WEEK;
        long first=Long.MAX_VALUE;
        int selected=0;
        boolean salary=false;
        boolean emergency=false;
        for (int n=1; n<=count; n++) {
            for (int kind=0; kind<2; kind++) {
                boolean income=kind==0;
                long due=week*WEEK+offset(n,income);
                if (due<=after) due+=WEEK;
                String id=contractId(n,income,due/WEEK);
                if (due<=through && due<first && !used.contains(id)) {
                    first=due;
                    selected=n;
                    salary=income;
                    emergency=false;
                }
            }
            // 每28日轮到少数自担维修责任的家庭。房东承担维修费用的出租住宅不向居民收取抢修款。
            if (n % 4 == 2) continue;
            long period=after/INSURANCE_PERIOD;
            period+=Math.floorMod(-(period+n),7);
            long incidentAt=period*INSURANCE_PERIOD+((n*11L+Math.max(0,n/28-1))%28)*DAY+12*HOUR+n*1000L;
            if (incidentAt<=after) incidentAt+=7*INSURANCE_PERIOD;
            if (incidentAt<first && incidentAt<=through && !used.contains(incidentId(n,incidentAt))) {
                first=incidentAt;
                selected=n;
                salary=false;
                emergency=true;
            }
        }
        if (selected==0) return null;
        String person=HouseholdMarketOpening.personId(selected);
        String account=HouseholdMarketOpening.accountId(selected);
        if (emergency)
            return new Obligation(incidentId(selected,first),"家庭管道突发漏水：已签授权紧急抢修自付额",
                    person,account,SERVICES,repairCost(selected),first);
        return new Obligation(contractId(selected,salary,first/WEEK), salary ? "家庭成员社区服务劳动合同周薪" : "已签伙食与居家服务周账单",
                salary ? OPERATOR : person, salary ? SERVICES : account, salary ? account : SERVICES,
                share(count,selected,salary),first);
    }

    private static String contractId(int n,boolean income,long week) {
        return PREFIX+n+(income ? ":wage:" : ":living:")+week;
    }

    private static String incidentId(int n,long at) { return PREFIX+n+":emergency:"+at/INSURANCE_PERIOD; }

    private static BigDecimal repairCost(int n) {
        boolean oldPipes=n%3==1;
        // EXP服务合同列价：出勤120元、配件480/720元、每工时90元，旧管网需5小时，其余3小时。
        return BigDecimal.valueOf(120+(oldPipes ? 720+5*90 : 480+3*90)).setScale(2);
    }

    static Bill offer(int count, int number, long now) {
        if (number<=0) return null;
        long cycle=now/MONTH;
        if (number==3 && cycle==0) return null; // 上述原住民第45日复核进修。
        long opened=(cycle*30+(number==1 ? 10 : number==2 ? 0 : number==3 ? 14 : (number*7)%21))*DAY;
        long expires=opened+(number==2 ? 3 : 8)*DAY;
        if (now<opened || now>=expires) return null;
        BigDecimal fee;
        if (number==1) fee=new BigDecimal("4400.00");
        else if (number==2) fee=new BigDecimal("3400.00");
        else if (number==3) fee=new BigDecimal("1200.00");
        else fee=share(count,number,false).multiply(BigDecimal.valueOf(2));
        return new Bill(PREFIX+number+":service:"+cycle,job(number).goal(),fee,expires);
    }

    static boolean paidOrApplying(Bill bill,List<WorldRuntime.Notice> delivered, Set<String> used) {
        if (bill==null) return false;
        // 发起到投递占用同一报价，失败回执释放，成功只购买一次。
        String key=bill.id()+":try:";
        int failed=0;
        for (var notice:delivered) if (notice.taskId().startsWith(key)) {
            if (notice.accepted()) return true;
            failed++;
        }
        return used.contains(key+failed);
    }

    private static Bill arrears(int n, WorldRuntime.Notice notice) {
        String prefix=PREFIX+n+":";
        if (notice.accepted() || !(notice.taskId().startsWith(prefix+"living:") || notice.taskId().startsWith(prefix+"emergency:"))) return null;
        return new Bill(PREFIX+n+":service:arrears-"+notice.taskId().substring(prefix.length()),
                "补付到期未付的生活或应急检修账单 "+notice.taskId(),notice.amount(),Long.MAX_VALUE);
    }

    static Bill availableOffer(int count,int n,long now,List<WorldRuntime.Notice> delivered,Set<String> used) {
        if (n==0) return null;
        for (var receipt:delivered) {
            var due=arrears(n,receipt);
            if (due!=null && !paidOrApplying(due,delivered,used)) return due;
        }
        var planned=offer(count,n,now);
        return paidOrApplying(planned,delivered,used) ? null : planned;
    }

    static Bill observedOffer(int count,int n,long at,String ref,List<WorldRuntime.Notice> delivered) {
        if (n==0 || ref==null) return null;
        for (var receipt:delivered) {
            if (receipt.deliveredAtMillis()>at) continue;
            var bill=arrears(n,receipt);
            if (bill!=null && ref.equals(bill.id())) return bill;
        }
        return offer(count,n,at);
    }

    static String nextPaymentTask(Bill bill,List<WorldRuntime.Notice> delivered) {
        long failed=delivered.stream().filter(n->!n.accepted() && n.taskId().startsWith(bill.id()+":try:")).count();
        return bill.id()+":try:"+failed;
    }

    static void describe(ObjectNode root,int count,int n,long now,List<WorldRuntime.Notice> delivered,
                         Set<String> used,BigDecimal available) {
        if (n==0) return;
        var life=root.putObject("householdLife");
        var objectives=root.at("/deliberation/objectives");
        if (objectives instanceof com.fasterxml.jackson.databind.node.ArrayNode list) {
            list.addObject().put("id","household:"+HouseholdMarketOpening.personId(n))
                    .put("purpose","照顾家庭日常收支并安排"+job(n).goal())
                    .put("source","本人家庭的有效劳动与日常服务合同")
                    .put("tradeoff","可保留现金、先承担其他职责或另选时机办理，资金实际到账后才可支付。");
        }
        life.put("source","EXP新档家庭履历与合同").put("person",HouseholdMarketOpening.personId(n))
                .put("occupation",occupation(n)).put("household",job(n).household()).put("goal",job(n).goal())
                .put("householdLabor","家庭成员按开局已签合约为社区提供"+job(n).name()+"服务，向家庭账户收取周薪。")
                .put("employerAndServiceProvider",OPERATOR).put("ownWithdrawable",available.toPlainString())
                .put("weeklyPay",share(count,n,true).toPlainString()).put("weeklyEssentialBill",share(count,n,false).toPlainString())
                .put("essentialCashShortfall",share(count,n,false).subtract(available).max(new BigDecimal("0.00")).toPlainString())
                .put("nextPayrollAt",nextDue(n,true,now)).put("nextEssentialBillAt",nextDue(n,false,now))
                .put("dwelling",n%4==2 ? "租住房屋，管道维修由房东承担" :
                        n%3==1 ? "自住旧管网住房，住户负担维修" : "家庭住宅，住户承担户内管道维修")
                .put("emergencyContract",n%4==2 ? "房东承担户内管道紧急抢修款。" :
                        "授权社区服务方发生漏水时抢修。出勤120元，旧管网配件720元加5工时、普通配件480元加3工时，每工时90元。到期可缺款待补。")
                .put("choices","周薪与已签生活费用到期双边结算。可保留现金、询问或接劳务、自愿办理可选服务，也可等待。");
        var family = job(n);
        life.putObject("savingsPlan").put("basicReserveWeeks",family.reserveWeeks())
                .put("targetCashReserve",essentialBill(count,n).multiply(BigDecimal.valueOf(family.reserveWeeks())).toPlainString())
                .put("investmentHorizonMonths",family.investmentMonths()).put("riskPreference",family.riskPreference())
                .put("basis","本人希望保留的基本生活费和闲余资金可接受的投资期限，实际可提现余额见 ownWithdrawable。");
        var bill=availableOffer(count,n,now,delivered,used);
        if(bill!=null) {
            life.putObject("serviceOffer").put("id",bill.id()).put("purpose",bill.description())
                    .put("amount",bill.amount().toPlainString()).put("payee",SERVICES)
                    .put("cashShortfall",bill.amount().subtract(available).max(new BigDecimal("0.00")).toPlainString())
                    .put("expiresAt",bill.expiresAt()).put("ifDeferred", bill.expiresAt()==Long.MAX_VALUE
                            ? "保留本笔欠付，可日后偿还。" : "本期不扣款，服务到期未购买则失效。");
        }
        String prefix=PREFIX+n+":";
        var rows=life.putArray("recentReceipts");
        int from=delivered.size(), seen=0;
        while(from>0 && seen<5) if(delivered.get(--from).taskId().startsWith(prefix)) seen++;
        for(int i=from;i<delivered.size();i++) {
            var note=delivered.get(i);
            if(note.taskId().startsWith(prefix)) rows.addObject().put("id",note.taskId()).put("accepted",note.accepted())
                    .put("reason",note.reason()).put("from",note.fromId()).put("to",note.toId())
                    .put("amount",note.amount().toPlainString()).put("at",note.deliveredAtMillis())
                    .put("purpose",note.taskId().contains(":service:") ? "本人选择办理的服务或补款" :
                            note.taskId().contains(":emergency:") ? "突发漏水抢修自付额" :
                            note.taskId().contains(":wage:") ? "家庭成员合同周薪" : "伙食与居家服务周账单");
        }
    }

    private static long nextDue(int n,boolean income,long now) {
        long due=now/WEEK*WEEK+offset(n,income);
        return due>now ? due : due+WEEK;
    }

    static boolean matches(JsonNode args,Bill offer,JsonNode input) {
        return args.isObject() && args.size()==1 && offer!=null && offer.id().equals(args.path("offerId").textValue())
                && offer.id().equals(input.at("/engineering/householdLife/serviceOffer/id").textValue());
    }
}
