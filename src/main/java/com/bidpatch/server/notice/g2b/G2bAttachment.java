package com.bidpatch.server.notice.g2b;

/**
 * One row of the G2B attachment-only OpenAPI ({@code getBidPblancListInfoAtchFileInfo02}).
 *
 * @param sequence     {@code atchSno}, or {@code null} when the row has no numeric sequence
 * @param documentKind {@code atchDocDivNm} such as {@code 공고서} or {@code 과업지시서}; may be {@code null}
 * @param fileName     {@code atchFileNm}; may be {@code null}
 * @param sourceUrl    {@code atchFileUrl}, already checked by {@link G2bNoticeClient#safeSource(String)}
 */
public record G2bAttachment(Integer sequence, String documentKind, String fileName, String sourceUrl) {
}
