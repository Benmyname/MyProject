package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;

import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;

import com.hmdp.utils.UserHolder;


import lombok.extern.slf4j.Slf4j;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;


/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

@Resource
private RedisIdWorker redisIdWorker;
@Resource
private RedissonClient redissonClient;
@Resource
private StringRedisTemplate stringRedisTemplate;
@Resource
private ISeckillVoucherService seckillVoucherService;

private static final DefaultRedisScript<Long> SECKILL_SCRIPT  ;
    static{
        SECKILL_SCRIPT = new DefaultRedisScript<>() ;
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

private final ExecutorService SECKILL_ORDER_EXECUTOR= Executors.newSingleThreadExecutor();
@PostConstruct
    private void init(){
        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
    }

    private class VoucherOrderHandler implements Runnable{
    String QUEUE_NAME = "stream.orders";
    VoucherOrderHandler(){}

        @Override
        public void run() {
            while (true){

                try {
                    //获取消息队列中的订单信息  xreadgroup group g1 c1 count 1 block 2000 streams stream.orders >
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1"),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                            StreamOffset.create(QUEUE_NAME, ReadOffset.lastConsumed())
                    );

                    //判断消息是否获取成功
                    if ( list== null || list.isEmpty()) {

                        //失败，继续下一次循环
                        continue;
                    }
//解析消息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);

                    //成功，创建订单
                    handlerVoucherOrder(voucherOrder);

                   //ack确认消息
                    stringRedisTemplate.opsForStream().acknowledge(QUEUE_NAME, "g1", record.getId());



                } catch (Exception e) {
                    log.error("处理订单异常",e);
                    handePendingList();
                }


            }

        }

        private void handePendingList() {
            while (true){ try {
                //获取消息队列中的订单信息  xreadgroup group g1 c1 count 1  streams stream.orders 0
                List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                        Consumer.from("g1", "c1"),
                        StreamReadOptions.empty().count(1),
                        StreamOffset.create(QUEUE_NAME, ReadOffset.from("0"))
                );

                //判断消息是否获取成功
                if ( list== null || list.isEmpty()) {


                   break;
                }
//解析消息
                MapRecord<String, Object, Object> record = list.get(0);
                Map<Object, Object> values = record.getValue();
                VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);

                //成功，创建订单
                handlerVoucherOrder(voucherOrder);

                //ack确认消息
                stringRedisTemplate.opsForStream().acknowledge(QUEUE_NAME, "g1", record.getId());



            } catch (Exception e) {
                log.error("处理订单异常",e);
                try {
                    Thread.sleep(20);
                } catch (Exception ex) {
                        log.error("出现休眠异常",ex);

                }

            }}
        }
    }
 /*   private class VoucherOrderHandler implements Runnable{

        @Override
        public void run() {
           while (true){
               //获取队列中的订单信息
               try {
                   VoucherOrder voucherOrder = orderTasks.take();

                   //创建订单
                   handlerVoucherOrder(voucherOrder);

               } catch (Exception e) {
                   log.error("处理订单异常",e);
               }


           }

        }
    }*/

    private void handlerVoucherOrder(VoucherOrder voucherOrder) throws InterruptedException {
        //获取用户id
        Long userId = voucherOrder.getUserId();
        //创建锁对象
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        //尝试获取锁
        boolean isLock = lock.tryLock(1L, TimeUnit.SECONDS);
        //判断是否获取锁成功
        if (!isLock) {
            log.error("不允许重复下单");
            return ;
        }
        try {

           proxy.createVoucherOrder(voucherOrder);
        } finally {
            //释放锁
            lock.unlock();
        }
    }





private  IVoucherOrderService proxy;
    @Override
    public Result seckillVoucher(Long voucherId) {
        //获取用户id
        Long userId = UserHolder.getUser().getId();
        //生成订单id
        Long orderId = redisIdWorker.nextId("order");
        //执行lua脚本
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(),
                userId.toString(),
                String.valueOf(orderId));
        //判断结果是否为0
        int r = result.intValue();
        if(r!= 0){
            //不为0，没有资格
            return Result.fail(r==1?"库存不足":"用户重复下单");
        }
//获取代理对象（事务）
        proxy = (IVoucherOrderService) AopContext.currentProxy();
        //返回订单id

        return Result.ok(orderId);
    }
   /* @Override
    public Result seckillVoucher(Long voucherId) {
        //获取用户id
        Long userId = UserHolder.getUser().getId();
        //执行lua脚本
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT,
                Collections.emptyList(),
              voucherId.toString(),
                userId.toString() );
        //判断结果是否为0
        int r = result.intValue();


        if(r!= 0){
            //不为0，没有资格
            return Result.fail(r==1?"库存不足":"用户重复下单");
        }



        //为0，有资格，把下单信息保存到阻塞队列中
        Long orderId = redisIdWorker.nextId("order");
        //创建订单
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(orderId);
        //用户id

        voucherOrder.setUserId(userId);
        //代金券id
        voucherOrder.setVoucherId(voucherId);
//放入阻塞队列
orderTasks.add(voucherOrder);
//获取代理对象（事务）
      proxy = (IVoucherOrderService) AopContext.currentProxy();
        //返回订单id

return Result.ok(orderId);
    }*/

    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        //一人一单
        Long userId = voucherOrder.getUserId();


//查询订单
        int count = query().eq("user_id", userId)
                .eq("voucher_id", voucherOrder.getVoucherId())
                .count();
        //判断是否存在
        if (count > 0) {
            //用户已购买
            log.error("用户{}已购买过该代金券",userId);
            return ;
        }
        //扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1") // set stock = stock - 1
                .eq("voucher_id", voucherOrder.getVoucherId()) // where voucher_id = voucherId
                .gt("stock", 0)
                .update();
        if (!success) {
            log.error("库存不足");
            return ;
        }



        save(voucherOrder);
        //返回订单id


    }

/*
@Override
public Result seckillVoucher(Long voucherId) throws InterruptedException {
    //1.查询优惠券
    SeckillVoucher voucher = seckillVoucherService.getById(voucherId);

    //判断秒杀是否开始
    if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
        return Result.fail("秒杀未开始");
    }
    //判断秒杀是否结束
    if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
        return Result.fail("秒杀已结束");
    }
    //判断库存是否充足
    if (voucher.getStock() < 1) {
        return Result.fail("库存不足");
    }
    Long userId = UserHolder.getUser().getId();
    //创建锁对象
    // SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
    RLock lock = redissonClient.getLock("lock:order:" + userId);
    //尝试获取锁
    boolean isLock = lock.tryLock(1L, TimeUnit.SECONDS);
    //判断是否获取锁成功
    if (!isLock) {
        return Result.fail("不允许重复下单");
    }
    try {
//获取代理对象（事务）
        IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
        return proxy.createVoucherOrder(voucherId);
    } finally {
        //释放锁
        lock.unlock();
    }

}



    @Transactional
    public  Result createVoucherOrder(Long voucherId) {
        //一人一单
        Long userId = UserHolder.getUser().getId();


//查询订单
        int count = query().eq("user_id", userId)
                .eq("voucher_id", voucherId)
                .count();
        //判断是否存在
        if (count > 0) {
            //用户已购买
            return Result.fail("用户已经购买过一次了");
        }
        //扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1") // set stock = stock - 1
                .eq("voucher_id", voucherId) // where voucher_id = voucherId
                .gt("stock", 0)
                .update();
        if (!success) {
            return Result.fail("库存不足");
        }


        //创建订单
        VoucherOrder voucherOrder = new VoucherOrder();
        //生成订单id
        Long orderId = redisIdWorker.nextId("order");
        voucherOrder.setId(orderId);
        //用户id

        voucherOrder.setUserId(userId);
        //代金券id
        voucherOrder.setVoucherId(voucherId);
        save(voucherOrder);
        //返回订单id

        return Result.ok(orderId);
    }

 */
}
//存在 synchronized 知识未完全掌握问题
//存在netty未学习的问题