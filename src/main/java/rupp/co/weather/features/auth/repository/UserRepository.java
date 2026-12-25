package rupp.co.weather.features.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import rupp.co.weather.features.auth.domain.User;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmailIgnoreCase(String email);

    Optional<User> findByPhone(String phone);

    Optional<User> findByTelegramChatId(String telegramChatId);

    List<User> findByRole(String role);
}
