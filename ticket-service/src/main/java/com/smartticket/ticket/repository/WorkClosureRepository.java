package com.smartticket.ticket.repository;

import com.smartticket.ticket.entity.WorkClosure;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface WorkClosureRepository
        extends JpaRepository<WorkClosure, Long>, JpaSpecificationExecutor<WorkClosure> {

    /** 未取消的臨時停班。 */
    List<WorkClosure> findByCancelledAtIsNull();

    /**
     * 只在尚未取消時寫入取消者與時間。條件判斷與更新在同一個敘述內由資料庫完成：併發取消時，
     * 後到者等到先到者的交易結束後條件不再成立，不會覆寫第一位取消者。
     *
     * @return 實際更新的筆數；0 表示紀錄不存在或已取消
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WorkClosure w set w.cancelledBy = :cancelledBy, w.cancelledAt = :cancelledAt "
            + "where w.id = :id and w.cancelledAt is null")
    int cancelIfActive(@Param("id") Long id, @Param("cancelledBy") String cancelledBy,
                       @Param("cancelledAt") LocalDateTime cancelledAt);
}
