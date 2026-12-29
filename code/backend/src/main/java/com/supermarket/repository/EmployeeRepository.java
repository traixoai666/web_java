package com.supermarket.repository;
import com.supermarket.domain.Employee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
public interface EmployeeRepository extends JpaRepository<Employee, Long> {
    boolean existsByEmployeeCode(String employeeCode);
    boolean existsByEmailIgnoreCase(String email);

    /** Khóa dòng nhân viên tới hết giao dịch để các yêu cầu mở ca đồng thời phải xếp hàng. */
    @Modifying
    @Query("update Employee e set e.fullName = e.fullName where e.id = :id")
    int lockRow(@Param("id") Long id);
}
