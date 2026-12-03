package com.smartticket.aiassist.assistant;

/**
 * 對話回覆。
 *
 * @param reply  給使用者看的文字；有呼叫函式時是依實際結果組成的訊息
 * @param action 本次實際嘗試的轉派；沒有呼叫函式時為 null
 */
public record ChatReply(String reply, AssignResult action) {
}
