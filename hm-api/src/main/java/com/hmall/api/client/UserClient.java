package com.hmall.api.client;

import com.hmall.api.dto.AddressDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "user-service")
public interface UserClient {

    /**
     * 查询当前登录用户的指定收货地址。
     *
     * <p>Feign 请求会由 hm-api 的公共拦截器自动透传当前线程中的
     * user-info。这里故意不增加 userId 参数，避免调用方或模型借此查询
     * 其他用户的地址；user-service 还会在 Controller 内再次检查地址归属。</p>
     */
    @GetMapping("/addresses/{addressId}")
    AddressDTO findAddressById(@PathVariable("addressId") Long addressId);

    /** 现有余额扣减契约保留给原有业务，确认式下单 Agent 不得调用它。 */
    @PutMapping("/users/money/deduct")
    void deductMoney(@RequestParam("pw") String pw, @RequestParam("amount") Integer amount);
}
