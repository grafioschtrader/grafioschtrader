package grafiosch.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

import grafiosch.entities.GNetMessageAnswer;

/**
 * Base repository interface for GNetMessageAnswer entities used by the library handler infrastructure.
 */
@NoRepositoryBean
public interface GNetMessageAnswerJpaRepositoryBase extends JpaRepository<GNetMessageAnswer, Integer> {

  /**
   * Finds auto-response rules for a given request message code, ordered by priority.
   *
   * @param requestMsgCode the request message code value
   * @return list of matching rules ordered by priority
   */
  List<GNetMessageAnswer> findByRequestMsgCodeOrderByPriority(byte requestMsgCode);
}
