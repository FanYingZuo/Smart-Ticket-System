package com.smartticket.ticket.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 檢查 keycloak/smart-ticket-realm.json 的第三方登入設定（docs/architecture.md 4.1），防止回歸。
 * 只檢查設定檔內容，不啟動 Keycloak，不能取代實際登入測試。
 */
class RealmIdentityProviderConfigTest {

    /** Surefire 的工作目錄為模組目錄 ticket-service/ */
    private static final Path REALM_FILE = Path.of("..", "keycloak", "smart-ticket-realm.json");

    /** 實測存在於 Keycloak 26.8.2 的類型；寫錯類型時匯入不會失敗，登入時才出現 NullPointerException */
    private static final String HARDCODED_ROLE_MAPPER = "oidc-hardcoded-role-idp-mapper";

    private static final List<String> BUSINESS_ROLES = List.of("EMPLOYEE", "ENGINEER", "ADMIN");

    private static JsonNode realm;

    @BeforeAll
    static void readRealmFile() throws IOException {
        realm = new ObjectMapper().readTree(REALM_FILE.toFile());
    }

    @Test
    void definesExactlyGithubAndGoogle() {
        assertThat(realm.path("identityProviders"))
                .extracting(provider -> provider.path("alias").asText())
                .containsExactlyInAnyOrder("github", "google");
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "google"})
    void providerIsEnabledAndTakesCredentialsFromEnvironment(String alias) {
        JsonNode provider = provider(alias);
        String envPrefix = alias.toUpperCase();

        assertThat(provider.path("providerId").asText()).isEqualTo(alias);
        assertThat(provider.path("enabled").asBoolean()).isTrue();
        assertThat(provider.path("linkOnly").asBoolean()).isFalse();
        // 不用 isEqualTo：失敗訊息會印出實際值，若有人誤填真實金鑰會跟著進測試輸出
        assertThat(("${" + envPrefix + "_CLIENT_ID}").equals(provider.path("config").path("clientId").asText()))
                .as("%s 的 clientId 必須是環境變數佔位字串", alias).isTrue();
        assertThat(("${" + envPrefix + "_CLIENT_SECRET}").equals(provider.path("config").path("clientSecret").asText()))
                .as("%s 的 clientSecret 必須是環境變數佔位字串", alias).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "google"})
    void providerKeepsDefaultFirstLoginFlowAndDoesNotTrustEmailOrStoreTokens(String alias) {
        JsonNode provider = provider(alias);

        // 要求欄位明確存在且為布林值，避免缺欄位時 asBoolean() 一律回 false 而誤判通過
        assertThat(provider.path("trustEmail").isBoolean()).isTrue();
        assertThat(provider.path("trustEmail").asBoolean()).isFalse();
        assertThat(provider.path("storeToken").isBoolean()).isTrue();
        assertThat(provider.path("storeToken").asBoolean()).isFalse();
        assertThat(provider.path("firstBrokerLoginFlowAlias").asText()).isEqualTo("first broker login");
    }

    /** 自訂 authenticationFlows 可能覆寫內建的 first broker login 流程，改變帳號建立與連結行為 */
    @Test
    void doesNotOverrideAuthenticationFlows() {
        assertThat(realm.has("authenticationFlows")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "google"})
    void grantsOnlyEmployeeAndOnlyWhenAccountIsFirstCreated(String alias) {
        List<JsonNode> mappers = mappers(alias);

        // 每個 IdP 只能有授予角色的這一個 mapper；新增任何 mapper 都要重新檢視此測試
        assertThat(mappers).hasSize(1);
        JsonNode mapper = mappers.get(0);
        assertThat(mapper.path("identityProviderMapper").asText()).isEqualTo(HARDCODED_ROLE_MAPPER);
        assertThat(mapper.path("config").path("role").asText()).isEqualTo("EMPLOYEE");

        // 生效的 sync mode 必須是 IMPORT：FORCE 會在每次登入重新授予角色，把已移除的 EMPLOYEE 加回去
        String providerSyncMode = provider(alias).path("config").path("syncMode").asText();
        String mapperSyncMode = mapper.path("config").path("syncMode").asText();
        assertThat(providerSyncMode).isEqualTo("IMPORT");
        assertThat(mapperSyncMode).isIn("INHERIT", "IMPORT");
    }

    /** 角色權限不自動繼承：業務角色若是組合角色，授予 EMPLOYEE 時可能連帶取得其他角色 */
    @Test
    void businessRolesAreNotComposite() {
        List<String> checked = new ArrayList<>();
        for (JsonNode role : realm.path("roles").path("realm")) {
            String name = role.path("name").asText();
            if (BUSINESS_ROLES.contains(name)) {
                assertThat(role.has("composite")).as("%s 不可設定 composite", name).isFalse();
                assertThat(role.has("composites")).as("%s 不可設定 composites", name).isFalse();
                checked.add(name);
            }
        }
        assertThat(checked).containsExactlyInAnyOrderElementsOf(BUSINESS_ROLES);
    }

    /** 預設角色與預設群組會套用到每個新帳號，帶業務角色會讓升級後的帳號出現多個業務角色 */
    @Test
    void defaultsDoNotGrantBusinessRoles() {
        List<JsonNode> defaults = new ArrayList<>();
        defaults.add(realm.path("defaultRole"));
        defaults.add(realm.path("defaultRoles"));
        defaults.add(realm.path("defaultGroups"));
        for (JsonNode role : realm.path("roles").path("realm")) {
            if (role.path("name").asText().startsWith("default-roles-")) {
                defaults.add(role);
            }
        }

        for (JsonNode node : defaults) {
            for (String businessRole : BUSINESS_ROLES) {
                assertThat(node.toString()).doesNotContain(businessRole);
            }
        }
    }

    private static JsonNode provider(String alias) {
        for (JsonNode provider : realm.path("identityProviders")) {
            if (alias.equals(provider.path("alias").asText())) {
                return provider;
            }
        }
        throw new AssertionError("realm 設定檔缺少 Identity Provider：" + alias);
    }

    private static List<JsonNode> mappers(String alias) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode mapper : realm.path("identityProviderMappers")) {
            if (alias.equals(mapper.path("identityProviderAlias").asText())) {
                result.add(mapper);
            }
        }
        return result;
    }
}
