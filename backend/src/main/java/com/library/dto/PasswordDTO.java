package com.library.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 个人中心修改密码请求参数
 */
@Data
public class PasswordDTO {

    /** 原密码 */
    @NotBlank(message = "原密码不能为空")
    private String oldPassword;

    /** 新密码：强度要求与注册一致，8-30 位且同时包含字母和数字 */
    @NotBlank(message = "新密码不能为空")
    @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,30}$",
            message = "新密码需 8-30 位，且同时包含字母和数字")
    private String newPassword;
}
