package com.hmdp.utils;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

//存在format 位运算未掌握问题
@Component
public class RedisIdWorker {

private static final long BEGIN_TIMESTAMP = 1769817600L;
/**
 * 序列号位数
 * */
    private static final long COUNT_BITS = 32L;
private final StringRedisTemplate stringRedisTemplate;

    public RedisIdWorker(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }
    public Long nextId(String keyPrefix) {

        //生成时间戳
LocalDateTime  now = LocalDateTime.now();
        long nowSecond = now.toEpochSecond(ZoneOffset.UTC);
        long timestamp = nowSecond - BEGIN_TIMESTAMP;
        String date= now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));

        //生成序列号
        //从redis中获取当前时间戳的序列号
        long count = stringRedisTemplate.opsForValue().increment("icr:" + keyPrefix + ":" + date);

        //拼接时间戳和序列号
        return timestamp << COUNT_BITS | count;
    }


}
