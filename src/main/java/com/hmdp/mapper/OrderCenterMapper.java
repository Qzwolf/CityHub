package com.hmdp.mapper;

import com.hmdp.dto.OrderCenterItem;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface OrderCenterMapper {
    OrderCenterItem selectOwnedOrder(@Param("orderId") Long orderId, @Param("userId") Long userId);

    List<OrderCenterItem> selectOwnedPage(@Param("userId") Long userId,
                                          @Param("status") Integer status,
                                          @Param("state") String state,
                                          @Param("offset") int offset,
                                          @Param("size") int size);

    long countOwnedPage(@Param("userId") Long userId,
                        @Param("status") Integer status,
                        @Param("state") String state);
}
