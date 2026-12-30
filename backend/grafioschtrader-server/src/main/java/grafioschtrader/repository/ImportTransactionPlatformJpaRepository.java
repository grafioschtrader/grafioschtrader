package grafioschtrader.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.entities.ImportTransactionPlatform;
import jakarta.persistence.LockModeType;

public interface ImportTransactionPlatformJpaRepository extends JpaRepository<ImportTransactionPlatform, Integer>,
    ImportTransactionPlatformJpaRepositoryCustom, UpdateCreateJpaRepository<ImportTransactionPlatform> {

  ImportTransactionPlatform findFristByNameContaining(String name);

  /**
   * Reads a template group and locks it until the transaction ends. The group cannot be deleted meanwhile, which
   * matters for the request for a new template, because it has no foreign key to the group. And two users or two calls
   * cannot compare and save templates of the group at the same time, which would store the same request twice.
   *
   * @param idTransactionImportPlatform the ID of the template group
   * @return the template group, or empty when it does not exist or was just deleted
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM ImportTransactionPlatform p WHERE p.idTransactionImportPlatform = ?1")
  Optional<ImportTransactionPlatform> findByIdAndLock(Integer idTransactionImportPlatform);
}
