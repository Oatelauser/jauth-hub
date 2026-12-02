package io.github.oatelauser.jauthhub;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
class AccountLifecycle {

    private static final int ID_MAX_LENGTH = 36;
    private static final int QUERY_MAX_LENGTH = 96;
    private static final String ADMIN_ROLE = "ROLE_ADMIN";

    private final AccountLifecycleStore accounts;
    private final DeveloperAccess access;
    private final ManagedClientStore clients;

    AccountLifecycle(AccountLifecycleStore accounts, DeveloperAccess access, ManagedClientStore clients) {
        this.accounts = accounts;
        this.access = access;
        this.clients = clients;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome requestDeletion(Authentication current) {
        if (!signedIn(current)) {
            return Outcome.FORBIDDEN;
        }
        String id = current.getName();
        var account = accounts.lockAccounts(id, id, id).stream().findFirst().orElse(null);
        if (!matchesSession(current, account)) {
            return Outcome.FORBIDDEN;
        }
        if (account.view().deletionState() != DeletionState.NONE) {
            return Outcome.UNCHANGED;
        }
        accounts.requestDeletion(id);
        accounts.audit("account.deletion_requested", id, id, null);
        return Outcome.APPLIED;
    }

    Optional<DeletionView> deletionStatus(Authentication current) {
        if (!signedIn(current)) {
            return Optional.empty();
        }
        return accounts.account(current.getName())
                .filter(account -> matchesSession(current, account))
                .map(account -> new DeletionView(
                        account.view().deletionState(), account.view().deletionRequestedAt()));
    }

    List<AccountView> lookup(Authentication admin, String query) {
        return lookup(admin, query, null);
    }

    List<AccountView> lookup(Authentication admin, String query, DeletionState filter) {
        String search = query == null ? "" : query.strip();
        if (search.length() > QUERY_MAX_LENGTH || !currentAdmin(admin)) {
            return List.of();
        }
        return accounts.lookup(search, filter);
    }

    Optional<AccountDetail> detail(Authentication admin, String targetId) {
        if (!validIdentifier(targetId) || !currentAdmin(admin)) {
            return Optional.empty();
        }
        return accounts.account(targetId)
                .map(record -> new AccountDetail(record.view(), accounts.applications(targetId)));
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome setEnabled(Authentication admin, String targetId, boolean enabled) {
        var change = lockAdminChange(admin, targetId, null);
        if (change.blocked() != null) {
            return change.blocked();
        }
        AccountView target = change.target();
        if (target.deletionState() == DeletionState.PROCESSING || target.deletionState() == DeletionState.COMPLETED) {
            return Outcome.INVALID_STATE;
        }
        if (target.enabled() == enabled) {
            return Outcome.UNCHANGED;
        }
        if (!enabled && !mayRetire(admin, target)) {
            return Outcome.FORBIDDEN;
        }
        accounts.setEnabled(targetId, enabled);
        accounts.audit(enabled ? "account.enabled" : "account.disabled", admin.getName(), targetId, null);
        return Outcome.APPLIED;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome beginDeletion(Authentication admin, String targetId) {
        var change = lockAdminChange(admin, targetId, null);
        if (change.blocked() != null) {
            return change.blocked();
        }
        AccountView target = change.target();
        if (target.deletionState() == DeletionState.PROCESSING) {
            return Outcome.UNCHANGED;
        }
        if (target.deletionState() != DeletionState.REQUESTED) {
            return Outcome.INVALID_STATE;
        }
        if (!mayRetire(admin, target)) {
            return Outcome.FORBIDDEN;
        }
        accounts.beginDeletion(targetId);
        accounts.audit("account.deletion_started", admin.getName(), targetId, null);
        return Outcome.APPLIED;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome transferApplication(Authentication admin, String targetId, String appId, String recipientId) {
        if (!validIdentifier(recipientId)) {
            return Outcome.INVALID_RECIPIENT;
        }
        var change = lockAdminChange(admin, targetId, recipientId);
        var blocked = applicationChangeBlocked(change, appId);
        if (blocked != null) {
            return blocked;
        }
        if (change.recipient() == null
                || change.recipient().deletionState() != DeletionState.NONE
                || !access.canManage(recipientId)) {
            return Outcome.INVALID_RECIPIENT;
        }
        try {
            clients.enforceOwnerQuota(recipientId);
        } catch (ClientRegistryException exception) {
            if (exception.reason() == ClientRegistryException.Reason.QUOTA_EXCEEDED) {
                return Outcome.RECIPIENT_QUOTA_EXCEEDED;
            }
            throw exception;
        }
        accounts.transferApplication(appId, recipientId);
        accounts.audit("app.ownership_released", admin.getName(), targetId, appId);
        accounts.audit("app.ownership_received", admin.getName(), recipientId, appId);
        return Outcome.APPLIED;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome disposeApplication(Authentication admin, String targetId, String appId) {
        var blocked = applicationChangeBlocked(lockAdminChange(admin, targetId, null), appId);
        if (blocked != null) {
            return blocked;
        }
        accounts.disposeApplication(appId);
        accounts.audit("app.disposed", admin.getName(), targetId, appId);
        return Outcome.APPLIED;
    }

    @Transactional(rollbackFor = Exception.class)
    public Outcome completeDeletion(Authentication admin, String targetId) {
        var change = lockAdminChange(admin, targetId, null);
        if (change.blocked() != null) {
            return change.blocked();
        }
        AccountView target = change.target();
        if (target.deletionState() == DeletionState.COMPLETED) {
            return Outcome.UNCHANGED;
        }
        if (target.deletionState() != DeletionState.PROCESSING) {
            return Outcome.INVALID_STATE;
        }
        if (accounts.hasOwnedApplications(targetId)) {
            return Outcome.OWNED_APPLICATIONS_REMAIN;
        }
        accounts.completeDeletion(target);
        accounts.audit("account.deleted", admin.getName(), targetId, null);
        return Outcome.APPLIED;
    }

    private Outcome applicationChangeBlocked(AdminChange change, String appId) {
        if (change.blocked() != null) {
            return change.blocked();
        }
        if (change.target().deletionState() != DeletionState.PROCESSING) {
            return Outcome.INVALID_STATE;
        }
        if (!validIdentifier(appId)
                || !accounts.lockOwnedApplication(change.target().id(), appId)) {
            return Outcome.NOT_FOUND;
        }
        return null;
    }

    private boolean mayRetire(Authentication admin, AccountView target) {
        return !target.id().equals(admin.getName())
                && (!target.admin() || !target.enabled() || accounts.hasOtherActiveAdmin(target.id()));
    }

    private AdminChange lockAdminChange(Authentication admin, String targetId, String recipientId) {
        if (!adminSession(admin)) {
            return AdminChange.failure(Outcome.FORBIDDEN);
        }
        if (!validIdentifier(targetId)) {
            return AdminChange.failure(Outcome.NOT_FOUND);
        }
        String actorId = admin.getName();
        accounts.lockAdminControl();
        var rows = accounts.lockAccounts(actorId, targetId, recipientId);
        var actor = findAccount(rows, actorId);
        if (!matchesSession(admin, actor) || !actor.view().admin()) {
            return AdminChange.failure(Outcome.FORBIDDEN);
        }
        var target = findAccount(rows, targetId);
        if (target == null) {
            return AdminChange.failure(Outcome.NOT_FOUND);
        }
        var recipient = findAccount(rows, recipientId);
        return new AdminChange(null, target.view(), recipient == null ? null : recipient.view());
    }

    private boolean currentAdmin(Authentication admin) {
        if (!adminSession(admin)) {
            return false;
        }
        var actor = accounts.account(admin.getName()).orElse(null);
        return matchesSession(admin, actor) && actor.view().admin();
    }

    private static AccountLifecycleStore.AccountRecord findAccount(
            List<AccountLifecycleStore.AccountRecord> rows, String id) {
        return rows.stream()
                .filter(row -> row.view().id().equals(id))
                .findFirst()
                .orElse(null);
    }

    private static boolean signedIn(Authentication current) {
        return current instanceof UsernamePasswordAuthenticationToken local && local.isAuthenticated();
    }

    private static boolean adminSession(Authentication admin) {
        return signedIn(admin)
                && admin.getAuthorities().stream().anyMatch(role -> ADMIN_ROLE.equals(role.getAuthority()));
    }

    private static boolean matchesSession(Authentication current, AccountLifecycleStore.AccountRecord account) {
        return account != null
                && account.view().enabled()
                && BrowserAccountSessions.matchesVersion(current.getDetails(), account.version());
    }

    private static boolean validIdentifier(String id) {
        return StringUtils.hasText(id) && id.length() <= ID_MAX_LENGTH;
    }

    enum DeletionState {
        /** No account deletion application has been submitted. */
        NONE,
        /** The user asked for deletion, and access continues until an administrator begins processing. */
        REQUESTED,
        /** The account is disabled while an administrator handles its application ownership. */
        PROCESSING,
        /** Personal records were removed and only the retired stable account identity remains. */
        COMPLETED
    }

    enum Outcome {
        /** The requested state change has committed. */
        APPLIED,
        /** Repeating this action has no additional effect. */
        UNCHANGED,
        /** The request lacks a current eligible administrator or account session. */
        FORBIDDEN,
        /** The account or an application owned by it could not be found. */
        NOT_FOUND,
        /** The current lifecycle state does not permit the operation. */
        INVALID_STATE,
        /** Application ownership still needs to be handled explicitly before deletion. */
        OWNED_APPLICATIONS_REMAIN,
        /** The new owner is unavailable or lacks developer management privileges. */
        INVALID_RECIPIENT,
        /** The new owner has reached the configured application quota. */
        RECIPIENT_QUOTA_EXCEEDED
    }

    record AccountView(
            String id,
            String username,
            String verifiedEmail,
            boolean enabled,
            boolean admin,
            boolean developer,
            boolean localPassword,
            boolean mfaEnrolled,
            DeletionState deletionState,
            OffsetDateTime deletionRequestedAt,
            OffsetDateTime deletionStartedAt,
            OffsetDateTime deletedAt) {}

    record AccountDetail(AccountView account, List<OwnedApplication> applications) {}

    record DeletionView(DeletionState state, OffsetDateTime requestedAt) {}

    record OwnedApplication(String id, String clientId, String name, boolean enabled, ManagedClientStore.Kind kind) {}

    private record AdminChange(Outcome blocked, AccountView target, AccountView recipient) {
        private static AdminChange failure(Outcome outcome) {
            return new AdminChange(outcome, null, null);
        }
    }
}
