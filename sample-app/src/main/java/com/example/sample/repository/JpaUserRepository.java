package com.example.sample.repository;

import org.springframework.repository.annotation.Repository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@Primary
public class JpaUserRepository implements UserRepository {

    @Override
    public List<String> findAll() {
        return List.of("alice", "bob");
    }
}
