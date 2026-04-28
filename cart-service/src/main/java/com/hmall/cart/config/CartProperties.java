package com.hmall.cart.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ClassName: CartProperties
 * Package: com.hmall.cart.config
 * Description:
 *
 * @Author charon
 * @Create 2026/4/14 18:26
 * @Version 1.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "hm.cart")
public class CartProperties {
    private Integer maxItems;
}
