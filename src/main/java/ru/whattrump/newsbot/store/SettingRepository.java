package ru.whattrump.newsbot.store;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SettingRepository extends JpaRepository<Setting, String> {

    List<Setting> findByNameIn(List<String> names);
}
