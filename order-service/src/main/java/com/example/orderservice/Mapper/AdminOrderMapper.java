package com.example.orderservice.Mapper;

import com.example.orderservice.pojo.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

@Mapper
public interface AdminOrderMapper {
    String REFUND_FILTER = " WHERE (#{refundPending} = FALSE OR status = 'REFUND_PENDING') ";

    @Select("SELECT COUNT(*) FROM orders" + REFUND_FILTER)
    long count(@Param("refundPending") boolean refundPending);

    @Select(OrderMapper.SELECT_ORDER + REFUND_FILTER + "ORDER BY created_at DESC, order_id DESC LIMIT #{size} OFFSET #{offset}")
    List<Order> page(@Param("size") int size, @Param("offset") int offset, @Param("refundPending") boolean refundPending);
}
