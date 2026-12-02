package io.github.oatelauser.jauthhub;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class ManagedApplicationActions {

    private final ManagedClientStore clients;
    private final JdbcTemplate jdbc;

    ManagedApplicationActions(ManagedClientStore clients, JdbcTemplate jdbc) {
        this.clients = clients;
        this.jdbc = jdbc;
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientStore.IssuedClient create(String actor, ManagedClientStore.ClientDraft draft) {
        var issued = clients.create(actor, draft);
        audit("app.created", actor, issued.client().id());
        return issued;
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientStore.ManagedClient update(String actor, String id, ManagedClientStore.ClientUpdate update) {
        var before = owned(actor, id);
        var after = clients.update(actor, id, update);
        if (before.securityVersion() != after.securityVersion()) {
            revokeIssued(id);
        }
        audit("app.updated", actor, id);
        return after;
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientStore.ManagedClient setEnabled(String actor, String id, boolean enabled) {
        if (clients.setEnabled(actor, id, enabled)) {
            if (!enabled) {
                revokeIssued(id);
            }
            audit(enabled ? "app.enabled" : "app.disabled", actor, id);
        }
        return owned(actor, id);
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientStore.IssuedClient rotate(String actor, String id) {
        var secret = clients.rotateSecret(actor, id);
        audit("app.secret_rotated", actor, id);
        return new ManagedClientStore.IssuedClient(owned(actor, id), secret);
    }

    @Transactional(rollbackFor = Exception.class)
    public ManagedClientStore.IssuedClient replace(String actor, String id) {
        var secret = clients.replaceSecret(actor, id);
        revokeIssued(id);
        audit("app.credentials_replaced", actor, id);
        return new ManagedClientStore.IssuedClient(owned(actor, id), secret);
    }

    private ManagedClientStore.ManagedClient owned(String actor, String id) {
        return clients.owned(actor, id)
                .orElseThrow(() -> new ClientRegistryException(ClientRegistryException.Reason.NOT_FOUND));
    }

    private void revokeIssued(String id) {
        jdbc.update("delete from oauth2_authorization where registered_client_id = ?", id);
    }

    private void audit(String event, String actor, String clientId) {
        jdbc.update("""
                insert into jauth_security_audit (event_id, event_type, actor_account_id, registered_client_id)
                values (?, ?, ?, ?)
                """, UUID.randomUUID().toString(), event, actor, clientId);
    }
}
