package com.smartticket.ticket.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 檢查 keycloak/smart-ticket-realm.json 的服務帳號設定（docs/architecture.md 4.1），防止回歸。
 * 只檢查設定檔內容，不啟動 Keycloak。
 */
class RealmServiceAccountConfigTest {

    private static final Path REALM_FILE = Path.of("..", "keycloak", "smart-ticket-realm.json");

    private static JsonNode realm;

    @BeforeAll
    static void readRealmFile() throws IOException {
        realm = new ObjectMapper().readTree(REALM_FILE.toFile());
    }

    @Test
    void ticketServiceClientOnlyAllowsClientCredentials() {
        JsonNode client = ticketServiceClient();

        for (String flag : List.of("publicClient", "standardFlowEnabled", "implicitFlowEnabled",
                "directAccessGrantsEnabled")) {
            assertThat(client.path(flag).isBoolean()).as(flag).isTrue();
            assertThat(client.path(flag).asBoolean()).as(flag).isFalse();
        }
        assertThat(client.path("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(client.path("redirectUris")).isEmpty();
    }

    @Test
    void clientSecretIsEnvironmentPlaceholder() {
        // 不用 isEqualTo：失敗訊息會印出實際值，若有人誤填真實金鑰會跟著進測試輸出
        assertThat("${TICKET_SERVICE_CLIENT_SECRET}".equals(ticketServiceClient().path("secret").asText()))
                .as("secret 必須是環境變數佔位字串").isTrue();
    }

    /** 指定 default client scopes 時不可漏掉 JwtDecoder 與角色判斷需要的三個。 */
    @Test
    void defaultClientScopesAreInheritedOrComplete() {
        JsonNode scopes = ticketServiceClient().path("defaultClientScopes");
        if (!scopes.isMissingNode()) {
            assertThat(scopes).extracting(JsonNode::asText).contains("basic", "profile", "roles");
        }
    }

    @Test
    void serviceRoleIsGrantedOnlyToTheServiceAccount() {
        assertThat(realm.path("roles").path("realm"))
                .extracting(role -> role.path("name").asText())
                .contains("SERVICE");

        List<JsonNode> holders = new ArrayList<>();
        for (JsonNode user : realm.path("users")) {
            if (user.path("realmRoles").toString().contains("\"SERVICE\"")) {
                holders.add(user);
            }
        }
        assertThat(holders).singleElement().satisfies(user -> {
            assertThat(user.path("username").asText()).isEqualTo("service-account-ticket-service");
            assertThat(user.path("serviceAccountClientId").asText()).isEqualTo("ticket-service");
            assertThat(user.has("credentials")).isFalse();
        });
        for (String node : List.of("defaultRole", "defaultRoles", "defaultGroups", "groups",
                "identityProviderMappers")) {
            assertThat(realm.path(node).toString()).as(node).doesNotContain("SERVICE");
        }
        for (JsonNode role : realm.path("roles").path("realm")) {
            assertThat(role.path("composites").toString()).doesNotContain("SERVICE");
        }
    }

    private static JsonNode ticketServiceClient() {
        for (JsonNode client : realm.path("clients")) {
            if ("ticket-service".equals(client.path("clientId").asText())) {
                return client;
            }
        }
        throw new AssertionError("realm 設定檔缺少 client ticket-service");
    }
}
