package com.syncspace.tasks;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/** Task activity rows; written by {@link TaskService}, read for the dashboard feed. */
public interface TaskActivityRepository extends JpaRepository<TaskActivity, UUID> {
}
