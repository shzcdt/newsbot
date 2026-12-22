package ru.whattrump.newsbot.store;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SeenHashRepository extends JpaRepository<SeenHash, String> {
}
