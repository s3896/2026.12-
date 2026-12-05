package com.example.orderservice.Mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface MallUserMapper {
    record Account(String userId, String username, String displayName, String passwordHash, String role,
                   long credentialsVersion, String avatarKey) {}

    String ACCOUNT = "SELECT user_id, username, display_name, password_hash, role, credentials_version, avatar_key FROM mall_users ";

    @Select(ACCOUNT + "WHERE username = #{username}")
    Account findByUsername(String username);

    @Select(ACCOUNT + "WHERE user_id = #{id}")
    Account findById(String id);

    @Select("SELECT credentials_version FROM mall_users WHERE user_id = #{id}")
    Long credentialsVersion(String id);

    @Update("""
            UPDATE mall_users SET username = #{username}, credentials_version = credentials_version + 1
            WHERE user_id = #{id} AND credentials_version = #{version}
            """)
    int changeUsername(@Param("id") String id, @Param("version") long version, @Param("username") String username);

    @Update("""
            UPDATE mall_users SET password_hash = #{hash}, credentials_version = credentials_version + 1
            WHERE user_id = #{id} AND credentials_version = #{version}
            """)
    int changePassword(@Param("id") String id, @Param("version") long version, @Param("hash") String hash);

    @Update("""
            UPDATE mall_users SET avatar_key = #{objectKey}
            WHERE user_id = #{id} AND credentials_version = #{version} AND avatar_key <=> #{previous,jdbcType=VARCHAR}
            """)
    int changeAvatar(@Param("id") String id, @Param("version") long version,
                     @Param("previous") String previous, @Param("objectKey") String objectKey);

    @Insert("""
            INSERT INTO mall_users (user_id, username, display_name, password_hash, role)
            VALUES (#{userId}, #{username}, #{displayName}, #{passwordHash}, #{role})
            """)
    void insert(Account account);
}
