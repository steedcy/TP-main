package com.airport.ai.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 编辑账号请求（JSAICCSKCX-147 / JSAICCSKCX-149 / SRS V2.0.1）。
 * 用户名不可修改，不在此 DTO 中暴露。
 */
public class UpdateUserRequest {

    @NotBlank(message = "请输入姓名")
    @Size(max = 32, message = "姓名最长32位")
    private String realName;

    @NotBlank(message = "请选择角色")
    @Pattern(regexp = "SYSTEM_ADMIN|OPERATOR|CONFIG_ADMIN", message = "角色不合法")
    private String role;

    @NotBlank(message = "请输入联系方式")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "请输入正确的11位手机号")
    private String contact;

    public String getRealName() { return realName; }
    public void setRealName(String realName) { this.realName = realName; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getContact() { return contact; }
    public void setContact(String contact) { this.contact = contact; }
}
