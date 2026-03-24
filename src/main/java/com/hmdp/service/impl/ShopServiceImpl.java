package com.hmdp.service.impl;


import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisData;
import com.hmdp.utils.SystemConstants;

import org.apache.tomcat.util.buf.StringUtils;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.*;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;
        @Resource
        private CacheClient cacheClient;




    @Override
    public Result queryById(Long id) {
        //缓存穿透
        //Shop shop =  cacheClient.queryWithPassThrough(CACHE_SHOP_KEY,id,Shop.class,this::getById,CACHE_SHOP_TTL,TimeUnit.MINUTES);
        //互斥锁解决缓存击穿
       // Shop shop = queryWithMutex(id);
        //逻辑过期解决缓存击穿
       Shop shop = cacheClient
               .queryWithLogicalExpire(CACHE_SHOP_KEY,id,Shop.class,this::getById,CACHE_SHOP_TTL,TimeUnit.MINUTES);
        if (shop == null) {
            return Result.fail("店铺不存在");
        }

        return Result.ok(shop);
        }



public void saveShopToRedis(Long id,Long expireSeconds) {
      //查询店铺数据
        Shop shop = getById(id);
    //封装逻辑过期时间
    RedisData redisData = new RedisData();
     redisData.setData(shop);
     redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireSeconds));

    //写入redis
     stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, JSONUtil.toJsonStr(redisData));
    }
    @Override
    @Transactional
    public Result update(Shop shop) {
        //1.校验id是否为空
        Long id = shop.getId();

        if (id == null) {
            return Result.fail("店铺id不能为空");
        }
        //更新数据库
       updateById(shop);
        //删除缓存
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);
        return Result.ok();
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        //判断是否需要根据坐标查询
        if(x==null||y==null){
            //不需要坐标查询
            // 根据类型分页查询
            Page<Shop> page = query()
                    .eq("type_id", typeId)
                    .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
            // 返回数据
            return Result.ok(page.getRecords());
        }


        //计算分页参数
int from =(current-1)*SystemConstants.DEFAULT_PAGE_SIZE;
        int end = current*SystemConstants.DEFAULT_PAGE_SIZE;

        //查询redis,距离排序，分页 result shopId distance
String key = SHOP_GEO_KEY + typeId;
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo().//GEOSEARCH KEY BYLONLAT X Y BTRADIUS 10 WITHDISTANCE
                search(key, GeoReference.fromCoordinate(x, y),
                new Distance(5000),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().
                        includeDistance()
                        .limit(end)
        );
        //解析id
if (results==null){
            return Result.ok(Collections.emptyList());
}
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> list = results.getContent();
if (list.size()<=from){
            return Result.ok(Collections.emptyList());
}
//截取from-end部分
        List<Long> ids= new ArrayList<>(list.size());
        Map<String,Distance> distanceMap = new HashMap<>(list.size());
       list.stream().skip(from).forEach(result -> {
          //获取店铺id
           String shopIdStr = result.getContent().getName();
           ids.add(Long.valueOf(shopIdStr));
           //获取距离
           Distance distance = result.getDistance();
           distanceMap.put(shopIdStr,distance);

       });
        //根据id查询店铺
        String idStr = StrUtil.join( ",",ids);

        List<Shop> shops = query()
                .in("id",ids)
                .last("order by field(id,"+idStr+")")
                .list();

        for (Shop shop : shops) {
            shop.setDistance(distanceMap.get(shop.getId().toString()).getValue());
        }
        //返回
        return Result.ok(shops);
    }
}
/* 问题分析:

  看第135行的代码:
  list.stream().skip(from).forEach(result -> {

  当 from 值大于等于 list.size() 时,skip(from) 会跳过所有元素,导致 ids 集合为空。

  具体场景:
  - 假设用户请求第2页 (current=2)
  - from = (2-1) * 10 = 10
  - end = 2 * 10 = 20
  - Redis查询限制返回20条,但实际只有8家店铺在范围内
  - list.size() = 8
  - skip(10) 跳过10条,但只有8条数据
  - 结果: ids 为空 → SQL语法错误
  */