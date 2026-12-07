package com.kitex.mom.mes.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在当前真实组织读取或修订稳定节点的原模具布局。 */
@Mapper
public interface MesRouteMoldCavityMapper {

	/** 老环境仍可维护原模具绑定，只有实际安装第 506 节后才读写穴位。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.read_route_mold_cavities_506(bigint,text,bigint)') IS NOT NULL
			  AND to_regprocedure('mom_mes.save_route_mold_cavities_506(bigint,text,bigint,text,text,integer,text,jsonb)') IS NOT NULL
			""")
	boolean installed();

	/** 读取本组织未删除的精确绑定及当前修订。 */
	@Select("SELECT mom_mes.read_route_mold_cavities_506(#{tenant}, #{factory}, #{binding})::text")
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("binding") long binding);

	/** 由原绑定行锁核作用域及并发版本，返回实际落库的完整布局。 */
	@Select(value = """
			SELECT mom_mes.save_route_mold_cavities_506(
			    #{tenant}, #{factory}, #{binding}, #{routeNode}, #{mold}, #{expected}, #{actor},
			    CAST(#{cavities} AS jsonb)
			)::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String save(@Param("tenant") long tenant, @Param("factory") String factory, @Param("binding") long binding,
			@Param("routeNode") String routeNode, @Param("mold") String mold, @Param("expected") int expected,
			@Param("actor") String actor, @Param("cavities") String cavities);
}
