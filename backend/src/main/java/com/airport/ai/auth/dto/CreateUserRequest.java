package com.airport.ai.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

/**
 * 对应附录B 6.2.1节，字段范围按TBD-06拍板结论（SRS V2.0.1 联系方式收窄为11位手机号）
 */
public class CreateUserRequest {

    @NotBlank(message = "请输入账号")
    @Size(min = 1, max = 32, message = "账号长度为1~32位")
    private String username;

    @NotBlank
    @Size(min = 8, max = 32)
    private String password;

    @NotBlank
    @Size(max = 32)
    private String realName;

    @NotBlank
    @Pattern(regexp = "SYSTEM_ADMIN|OPERATOR|CONFIG_ADMIN")
    private String role;

    @NotBlank(message = "请输入联系方式")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "请输入正确的11位手机号")
    private String contact;

    public String getUsername() { return username; }
    public void setUsername(String username) {
        this.username = username == null ? null : username.trim().toLowerCase(Locale.ROOT);
    }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getRealName() { return realName; }
    public void setRealName(String realName) { this.realName = realName; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getContact() { return contact; }
    public void setContact(String contact) { this.contact = contact; }
}
