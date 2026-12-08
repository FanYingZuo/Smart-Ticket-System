package com.smartticket.aiassist.triage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 選用的真實 OpenAI 整合測試：僅在環境變數 OPENAI_API_KEY 存在時執行，否則跳過。
 * 命名為 *IT，surefire 預設不會掃到；需以 -Dtest=TicketTriageServiceOpenAiIT 明確指定。
 * 金鑰只來自環境變數（application.yml 的 ${OPENAI_API_KEY:not-configured}），本檔不含也不輸出金鑰。
 * 因為是真實模型，只斷言格式與白名單，不斷言精確分類。
 */
@EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class TicketTriageServiceOpenAiIT {

    @Autowired
    TicketTriageService service;

    @Autowired
    TriageProperties properties;

    @Test
    void networkIssueIsClassifiedWithinWhitelist() {
        TriageResult result = service.triage(
                "整個辦公室無法連網",
                "今天早上 9 點起，3 樓整層的有線與無線網路都無法連線，所有同事都受影響，無法存取內部系統與網際網路。");

        assertSuccessWithinWhitelist("網路問題", result);
    }

    @Test
    void softwareInstallRequestIsClassifiedWithinWhitelist() {
        TriageResult result = service.triage(
                "申請安裝 Visual Studio Code",
                "因專案需要，請協助在我的工作用筆電安裝 Visual Studio Code，並確認公司授權政策允許。");

        assertSuccessWithinWhitelist("軟體安裝申請", result);
    }

    @Test
    void vagueDescriptionDoesNotThrow() {
        TriageResult result = service.triage("嗯", "asdf 那個東西好像怪怪的");

        assertThat(result).as("模糊描述必須回傳結果而非丟例外").isNotNull();
        if (result.isSuccess()) {
            assertSuccessWithinWhitelist("模糊描述", result);
        } else {
            assertThat(result.failure()).as("失敗時必須帶明確的 TriageFailure").isNotNull();
            System.out.println("[OpenAI IT] 模糊描述 -> failure=" + result.failure());
        }
    }

    private void assertSuccessWithinWhitelist(String caseName, TriageResult result) {
        assertThat(result.isSuccess())
                .as("%s 應分類成功，失敗原因代碼（TriageFailure）：%s", caseName, result.failure())
                .isTrue();
        TicketTriage t = result.triage();
        assertThat(t.priority()).isIn("P1", "P2", "P3");
        assertThat(t.category()).isIn(properties.categories());
        assertThat(t.suggestedTeam()).isIn(properties.teams());
        assertThat(t.estimatedHours()).isPositive();
        // 只印欄位摘要，不印 prompt、回應原文或金鑰
        System.out.println("[OpenAI IT] " + caseName + " -> category=" + t.category()
                + ", priority=" + t.priority() + ", team=" + t.suggestedTeam()
                + ", estimatedHours=" + t.estimatedHours());
    }
}
