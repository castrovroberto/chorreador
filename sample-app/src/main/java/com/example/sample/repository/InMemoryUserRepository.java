package com.example.sample.repository;

import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class InMemoryUserRepository implements UserRepository {

    @Override
    public List<String> findAll() {
        return List.of("cached-alice");
    }
}
