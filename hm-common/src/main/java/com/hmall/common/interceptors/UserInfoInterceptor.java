package com.hmall.common.interceptors;

import cn.hutool.core.util.StrUtil;
import com.hmall.common.utils.UserContext;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * ClassName: UserInfoInterceptor
 * Package: com.hmall.common.interceptors
 * Description:
 *
 * @Author charon
 * @Create 2026/4/14 16:57
 * @Version 1.0
 */
public class UserInfoInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 1.获取用户信息
        String userInfo = request.getHeader("user-info");
        // 2.判断是否获取到了用户信息
        if(StrUtil.isNotBlank(userInfo)){
            // 3.将用户信息保存到request中
            UserContext.setUser(Long.valueOf(userInfo));
        }
        // 4.放行
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) throws Exception {
        // 清空用户信息
        UserContext.removeUser();
    }
}
