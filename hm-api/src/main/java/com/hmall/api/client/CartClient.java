package com.hmall.api.client;

import com.hmall.api.dto.CartItemDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Collection;
import java.util.List;

/**
 * ClassName: CartClient
 * Package: com.hmall.api.client
 * Description:
 *
 * @Author charon
 * @Create 2026/4/11 18:43
 * @Version 1.0
 */
@FeignClient(name = "cart-service")
public interface CartClient {
    @GetMapping("/carts")
    List<CartItemDTO> queryMyCart();

    @DeleteMapping("/carts")
    public void deleteCartItemByIds(@RequestParam("ids") Collection<Long> itemIds);
}
