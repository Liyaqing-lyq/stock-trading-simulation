package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 已登记自然人财产主体用原生事件申请的个人零资产证券账户。 */
final class PersonalAccountOpening {
    static final String EVENT = "PERSONAL_SECURITIES_ACCOUNT_OPENED_V1";
    static final String RESULT = "PERSONAL_SECURITIES_ACCOUNT_OPENED";
    static final String SOURCE = "本人申请开立的零资产证券账户";
    static final String COMMAND = "personal-account-open:";
    static final String TOOL = "personal.account.open";
    static final BigDecimal ZERO = new BigDecimal("0.00");

    static final String TASK = "PERSONAL_SECURITIES_ACCOUNT_APPLICATION_V1";
    static final String MANUAL_TASK = "PERSONAL_SECURITIES_ACCOUNT_MANUAL_APPLICATION_V1";

    static Long duration(DecisionModel.Config config, String tool) {
        return config.actionMillisByTool().get(TOOL.equals(tool) ? PersonalMarket.SUBMIT : tool);
    }

    record Action(String actionId, String personPartyId) {}
    record Manual(String personPartyId, String clientId, long observedMillis, Long observedPosition) {
        String commandId() {
            return (observedPosition == null ? PersonalOrderDesk.prefix(personPartyId)
                    : "role-account-open:" + personPartyId.length() + ":" + personPartyId + ":") + clientId;
        }
    }
    record Receipt(String personPartyId, String ownerId, String accountId, long position, long timeMillis) {}
    record Request(String personPartyId, long expectedPosition) {}

    private PersonalAccountOpening() {}

    static Receipt eligible(String runId, OpeningRegistry registry, RoleAccess.State access,
                            Map<String, CashLedger.CashAccount> accounts, String person, long position, long now) {
        if (!RunManifest.usesBoardAudienceOpening(runId) || registry == null || access == null || person == null
                || "research-system".equals(person) || access.personAccounts().stream().anyMatch(a -> person.equals(a.personPartyId())))
            return null;
        var owners = registry.owners().stream().filter(o -> o.kind() == OpeningRegistry.OwnerKind.PERSON
                && person.equals(o.partyId())).toList();
        if (owners.size() == 1 && RunManifest.householdCount(runId) > 0) {
            var wallet = accounts.entrySet().stream().filter(entry -> owners.get(0).ownerId().equals(entry.getValue().ownerId())
                    && HouseholdMarketOpening.WALLET_SOURCE.equals(entry.getValue().source())).findFirst();
            if (wallet.isPresent()) return new Receipt(person, owners.get(0).ownerId(), wallet.get().getKey(), position, now);
        }
        String account = "PERSON-SEC-" + person;
        if (owners.size() != 1 || accounts.containsKey(account) || access.accounts().stream().anyMatch(a -> account.equals(a.accountId())))
            return null;
        return new Receipt(person, owners.get(0).ownerId(), account, position, now);
    }

    static RoleAccess.State withAccount(RoleAccess.State before, Receipt receipt) {
        var accounts = new ArrayList<>(before.accounts());
        if (accounts.stream().noneMatch(a -> a.accountId().equals(receipt.accountId())))
            accounts.add(new RoleAccess.AccountBinding(receipt.accountId(), receipt.ownerId()));
        var personals = new ArrayList<>(before.personAccounts());
        personals.add(new RoleAccess.PersonAccount(receipt.accountId(), receipt.personPartyId()));
        return new RoleAccess.State(accounts, personals, before.mandates(), before.appointments(), before.founderGrants());
    }

    static List<CashLedger.OpeningAccount> registeredAccounts(List<CashLedger.OpeningAccount> openings,
                                                               Map<String, CashLedger.CashAccount> accounts) {
        if (accounts.size() == openings.size()) return openings;
        var all = new ArrayList<>(openings);
        accounts.forEach((id, account) -> {
            if (SOURCE.equals(account.source()))
                all.add(new CashLedger.OpeningAccount(id, account.ownerId(), ZERO, SOURCE));
        });
        return all;
    }
}
