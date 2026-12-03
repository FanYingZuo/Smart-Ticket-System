package com.smartticket.aiassist.assistant;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 提供給模型呼叫的唯一函式（可呼叫範圍白名單）。每個請求建立一個實例，持有該呼叫者的 Token。
 * <p>
 * 模型給的參數一律驗證：組別須在白名單內，工單編號須以 #1234、工單 1234 的形式出現在使用者訊息中；每個請求最多執行一次。
 * returnDirect：函式結果不再送回模型，有呼叫函式時回覆由程式依實際結果組成。
 */
class AssignTicketTool {

    private final TicketServiceClient client;
    private final List<String> teams;
    private final String userMessage;
    private final String accessToken;
    private final String requestId;

    private AssignResult result;
    private boolean closed;

    AssignTicketTool(TicketServiceClient client, List<String> teams, String userMessage,
            String accessToken, String requestId) {
        this.client = client;
        this.teams = teams;
        this.userMessage = userMessage;
        this.accessToken = accessToken;
        this.requestId = requestId;
    }

    @Tool(name = "assignTicket", description = "把一張工單轉派給另一個組別。只在使用者明確要求轉派時呼叫。",
            returnDirect = true)
    public synchronized String assignTicket(
            @ToolParam(description = "使用者訊息中以 #1234 或「工單 1234」指明的工單編號，只填數字") Long ticketId,
            @ToolParam(description = "目標組別代號，必須是系統提示列出的其中一個") String team) {
        if (closed || result != null) {
            // 已逾時結束，或本次請求已執行過
            return "rejected";
        }
        String target = team == null ? null : teams.stream()
                .filter(name -> name.equalsIgnoreCase(team.trim()))
                .findFirst().orElse(null);
        if (ticketId == null || ticketId <= 0 || !mentioned(ticketId)) {
            result = invalid(null, target, "無法從訊息確認工單編號，請寫明例如 #1234");
        } else if (target == null) {
            result = invalid(ticketId, null, "不支援的組別，可用組別：" + String.join("、", teams));
        } else {
            result = client.assign(ticketId, target, accessToken, requestId);
        }
        return result.message();
    }

    /** 之後不再接受呼叫，回傳已發生的結果（沒有則為 null）。進行中的呼叫會先完成。 */
    synchronized AssignResult close() {
        closed = true;
        return result;
    }

    private boolean mentioned(long ticketId) {
        // 只接受 #1234、工單 1234 這類寫法，避免把訊息裡的其他數字當成工單編號
        return Pattern.compile("(?i)(?:#|工單|單號|ticket)\\s*(?:編號)?\\s*#?\\s*" + ticketId + "(?![0-9])")
                .matcher(userMessage).find();
    }

    private static AssignResult invalid(Long ticketId, String team, String message) {
        return new AssignResult(ticketId, team, false, "INVALID_ARGUMENT", message);
    }
}
