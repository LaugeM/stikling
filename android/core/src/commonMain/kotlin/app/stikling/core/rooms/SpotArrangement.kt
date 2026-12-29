package app.stikling.core.rooms

import kotlin.math.*

/** RoomMap.Layout.cs. Work in metres, not pixels, so rotation and font scale never change stored positions. */
internal fun arrangeSeeds(spots:List<SpotSeed>, w:Double, d:Double) {
    fun placed(s:SpotSeed)=when(s.side){MapSide.Back,MapSide.Front->s.x!=null;MapSide.Left,MapSide.Right->s.y!=null;MapSide.Middle->s.x!=null||s.y!=null;null->false}
    fun shares(s:SpotSeed,b:FloorBox) {
        if(s.x==null) s.x=if(w-b.width>.001) (b.x/(w-b.width)).coerceIn(0.0,1.0) else .5
        if(s.y==null) s.y=if(d-b.depth>.001) (b.y/(d-b.depth)).coerceIn(0.0,1.0) else .5
    }
    val taken=spots.filter(::placed).map { it.box(w,d) }.toMutableList()
    val walls=listOf(MapSide.Back,MapSide.Left,MapSide.Right,MapSide.Front)
    fun width(s:SpotSeed,k:Double)=max(.15,round(s.width*k*1000)/1000)
    fun depth(s:SpotSeed,k:Double)=max(.15,round(s.depth*k*1000)/1000)
    fun across(side:MapSide)=side==MapSide.Back||side==MapSide.Front
    fun free(b:FloorBox,g:Double,others:List<FloorBox>)=b.x>=0 && b.y>=0&&b.x+b.width<=w&&b.y+b.depth<=d&&others.none {
        b.x<it.x+it.width+g-1e-6&&it.x<b.x+b.width+g-1e-6&&b.y<it.y+it.depth+g-1e-6&&it.y<b.y+b.depth+g-1e-6
    }
    fun locate(s:SpotSeed,side:MapSide,k:Double,others:List<FloorBox>):FloorBox? {
        val a=width(s,k); val o=depth(s,k); val corner=.05*k; val g=.2*k;val aisle=.4*k
        if(side==MapSide.Middle) {
            fun steps(n:Double)=sequence { val m=n/2;var offset=0.0;while(m-offset>=aisle){yield(m-offset);if(offset>0)yield(m+offset);offset+=max(.1,max(w,d)/30)} }
            for(y in steps(d-o))for(x in steps(w-a)) {val b=FloorBox(x,y,a,o);if(free(b,aisle,others)) return b}
        } else {
            for(s0 in (others.map { if(across(side))it.x+it.width+g else it.y+it.depth+g }+corner).sorted()) {
                if(s0<corner)continue
                if(s0+a>(if(across(side))w else d)-corner)break
                val b=when(side){MapSide.Back->FloorBox(s0,0.0,a,o);MapSide.Front->FloorBox(s0,d-o,a,o);MapSide.Left->FloorBox(0.0,s0,o,a);else->FloorBox(w-o,s0,o,a)}
                if(free(b,g,others))return b
            }
        }
        return null
    }
    for(s in spots.filter{!it.guessed&&!placed(it)}) {
        for(side in s.side?.let(::listOf)?:walls+MapSide.Middle){
            val b=locate(s,side,1.0,taken)?:continue;s.side=side;shares(s,b);break
        }
        if(s.side==null)s.side=MapSide.Middle
        taken.add(s.box(w,d))
    }
    val unplaced=spots.filter{it.guessed}; if(unplaced.isEmpty())return
    var k=1.0
    while(k>.1) {
        val others=taken.toMutableList(); val left=unplaced.toMutableList()
        val found=mutableListOf<Triple<SpotSeed,MapSide,FloorBox>>()
        for(side in walls) {
            val before=others.size;val on=mutableListOf<Pair<SpotSeed,FloorBox>>()
            for(s in left.toList()) {
                val b=locate(s,side,k,others)?:continue;others.add(b);on.add(s to b);left.remove(s)
            }
            if(on.isEmpty())continue
            val order=on.sortedBy { if(across(side))it.second.x else it.second.y }
            val last=order.last().second;val rest=max(0.0,if(across(side)) w-.05*k-last.x-last.width else d-.05*k-last.y-last.depth)
            val spread=order.mapIndexed { i,(s,b) -> val by=rest*(i+.5)/order.size
                s to if(across(side)) b.copy(x=b.x+by) else b.copy(y=b.y+by) }
            val use=if(spread.all{free(it.second,.2*k,others.take(before))}) spread else order
            while(others.size>before)others.removeAt(others.lastIndex)
            for((s,b) in use){others.add(b);found.add(Triple(s,side,b))}
        }
        for(s in left){val b=locate(s,MapSide.Middle,k,others)?:break;others.add(b);found.add(Triple(s,MapSide.Middle,b))}
        if(found.size==unplaced.size) {
            for((s,side,b) in found){s.width=width(s,k);s.depth=depth(s,k);s.side=side;shares(s,b)}
            return
        }
        k*=.8
    }
    val n=max(1,ceil(sqrt(unplaced.size*w/d)).toInt());val nc=(unplaced.size+n-1)/n
    for((i,s) in unplaced.withIndex()){
        val cw=w/n;val cd=d/nc;s.width=max(.15,round(min(s.width,cw*.8)*1000)/1000);s.depth=max(.15,round(min(s.depth,cd*.8)*1000)/1000)
        s.side=MapSide.Middle;shares(s,FloorBox((i%n+.5)*cw-s.width/2,(i/n+.5)*cd-s.depth/2,s.width,s.depth))
    }
}
