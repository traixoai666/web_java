package com.supermarket.repository;
import com.supermarket.domain.PosShift;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PosShiftRepository extends JpaRepository<PosShift, Long> {
    @EntityGraph(attributePaths = {"employee", "warehouse"})
    Optional<PosShift> findFirstByEmployeeIdAndStatusOrderByOpenedAtDesc(Long employeeId, PosShift.Status status);

    @EntityGraph(attributePaths = {"employee", "warehouse"})
    Optional<PosShift> findWithDetailsById(Long id);

    @EntityGraph(attributePaths = {"employee", "warehouse"})
    @Query("select s from PosShift s order by s.openedAt desc")
    List<PosShift> findRecent(Pageable page);

    @EntityGraph(attributePaths = {"employee", "warehouse"})
    @Query("select s from PosShift s where s.warehouse.id = :warehouseId order by s.openedAt desc")
    List<PosShift> findRecentForWarehouse(@Param("warehouseId") Long warehouseId, Pageable page);

    /** Khóa dòng ca tới hết giao dịch để ghi nhận tiền và kết ca không chen vào nhau. */
    @Modifying
    @Query("update PosShift s set s.openingCash = s.openingCash where s.id = :id")
    int lockRow(@Param("id") Long id);

    @Query("select s.status from PosShift s where s.id = :id")
    PosShift.Status currentStatus(@Param("id") Long id);

    // Cập nhật thẳng từng cột (không qua entity) để không ghi đè trạng thái CLOSED vừa được giao dịch khác lưu.
    @Modifying
    @Query("update PosShift s set s.cashSales = :cash, s.expectedCash = s.openingCash + :cash where s.id = :id")
    int updateCashSales(@Param("id") Long id, @Param("cash") BigDecimal cash);

    @Modifying
    @Query("update PosShift s set s.transferSales = :transfer where s.id = :id")
    int updateTransferSales(@Param("id") Long id, @Param("transfer") BigDecimal transfer);
}
