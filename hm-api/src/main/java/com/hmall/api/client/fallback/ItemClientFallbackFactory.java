package com.hmall.api.client.fallback;

import cn.hutool.core.collection.CollUtil;
import com.hmall.api.client.ItemClient;
import com.hmall.api.dto.ItemDTO;
import com.hmall.api.dto.OrderDetailDTO;
import com.hmall.api.dto.PageDTO;
import com.hmall.common.utils.CollUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;

import java.util.Collection;
import java.util.List;

/**
 * ClassName: ItemClientFallbackFactory
 * Package: com.hmall.api.fallback
 * Description:
 *
 * @Author charon
 * @Create 2026/4/15 18:09
 * @Version 1.0
 */
@Slf4j
public class ItemClientFallbackFactory implements FallbackFactory<ItemClient> {
    @Override
    public ItemClient create(Throwable cause) {
        return new ItemClient() {
            @Override
            public PageDTO<ItemDTO> searchItems(String key, String category, String brand,
                                                Integer minPrice, Integer maxPrice,
                                                Integer pageNo, Integer pageSize) {
                log.error("搜索商品失败！", cause);
                throw new RuntimeException(cause);
            }

            @Override
            public List<ItemDTO> queryItemByIds(Collection<Long> ids) {
                log.error("查询商品失败！", cause);
                return CollUtils.emptyList();
            }

            @Override
            public void deductStock(List<OrderDetailDTO> items) {
                log.error("扣减商品库存失败！", cause);
                throw new RuntimeException(cause);
            }

            @Override
            public void restoreStockByDetails(List<OrderDetailDTO> items) {
                log.error("恢复库存失败！", cause);
                throw new RuntimeException(cause);
            }
        };
    }
}
