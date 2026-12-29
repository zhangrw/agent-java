package com.example.agentweb;

import org.apache.ibatis.annotations.Select;

interface AccountMapper {
    @Select("SELECT username FROM agent_account WHERE token_digest = #{digest} AND enabled = 1")
    String activeUsername(String digest);
}
