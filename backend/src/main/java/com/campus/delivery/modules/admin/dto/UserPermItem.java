package com.campus.delivery.modules.admin.dto;

/**
 * 个人权限设置项。
 *
 * @param permission 权限码，如 dish:write
 * @param effect     ALLOW 额外授权 / DENY 单独禁用；为空视为不设置
 */
public record UserPermItem(String permission, String effect) {
}
