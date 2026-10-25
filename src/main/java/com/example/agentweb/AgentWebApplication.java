package com.example.agentweb;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({AgentProperties.class, ToolProperties.class,
        com.example.agentweb.execution.ExecutionProperties.class,
        com.example.agentweb.execution.cube.CubeSandboxProperties.class})
public class AgentWebApplication {
    public static void main(String[] args) { SpringApplication.run(AgentWebApplication.class, args); }
}
