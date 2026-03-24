package com.hmdp.utils;

import cn.hutool.core.lang.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;


import java.util.Collections;
import java.util.concurrent.TimeUnit;

public class SimpleRedisLock implements ILock{


    private final String name;
    private final StringRedisTemplate stringRedisTemplate;
    private static final String KEY_PREFIX = "lock:";
    private static final String ID_PREFIX = UUID.randomUUID().toString(true)+"-";
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT  ;
static{
        UNLOCK_SCRIPT = new DefaultRedisScript<>() ;
        UNLOCK_SCRIPT.setLocation(new ClassPathResource("unlock.lua"));
        UNLOCK_SCRIPT.setResultType(Long.class);
}
    public SimpleRedisLock(String name, StringRedisTemplate stringRedisTemplate) {
        this.name = name;
        this.stringRedisTemplate = stringRedisTemplate;
    }
    @Override
    public boolean tryLock(long timeoutSec) {
        // 1. 构造锁的key
        String lockKey = KEY_PREFIX + name;
        // 2. 构造线程标识
        String threadId = ID_PREFIX + Thread.currentThread().getId();
        // 3. 尝试获取锁
        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, threadId, timeoutSec, TimeUnit.SECONDS);
        // 4. 返回结果
        return Boolean.TRUE.equals(success);
    }
    @Override
    public void unlock() {
        // 调用lua脚本
        stringRedisTemplate.execute(
                UNLOCK_SCRIPT,
                Collections.singletonList(KEY_PREFIX + name),
                ID_PREFIX + Thread.currentThread().getId()
        );

        }

/*
    @Override
    public void unlock() {
        // 1. 构造锁的key
        String lockKey = KEY_PREFIX + name;
        // 2. 构造线程标识
        String threadId = ID_PREFIX + Thread.currentThread().getId();
        // 3. 判断是否是当前线程占有的锁
        String id = stringRedisTemplate.opsForValue().get(lockKey);
        if(threadId.equals(id)){
            // 4. 释放锁
            stringRedisTemplate.delete(lockKey);
        }*/






    }
