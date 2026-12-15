package vn.tdh.quet3d.analysis

import org.json.JSONArray
import org.json.JSONObject
import vn.tdh.quet3d.mesh.Mesh
import kotlin.math.*
import java.util.Locale

 data class Polyline2D(val pts:List<DoubleArray>,val closed:Boolean)
 data class Section(val axis:String,val offsetMm:Double,val polylines:List<Polyline2D>)
 data class Obb(val centerMm:DoubleArray,val axes:List<DoubleArray>,val dimensionsMm:DoubleArray,val minMm:DoubleArray,val maxMm:DoubleArray)
 data class PlaneFit(val normal:DoubleArray,val distanceMm:Double,val areaMm2:Double,val centerMm:DoubleArray,val relations:List<String>)
 data class HoleFit(val centerMm:DoubleArray,val axis:DoubleArray,val diameterMm:Double,val type:String,val rmsMm:Double)
data class Analysis(val obb:Obb,val planes:List<PlaneFit>,val sections:List<Section>,val holes:List<HoleFit>,val surfaceAreaMm2:Double,val volumeMm3:Double?) {
    fun toJson():JSONObject {
        val root=JSONObject()
        val obbJson=JSONObject()
            .put("centerMm",arr(obb.centerMm))
            .put("axes",JSONArray().also{array->obb.axes.forEach{array.put(arr(it))}})
            .put("dimensionsMm",arr(obb.dimensionsMm))
            .put("minMm",arr(obb.minMm))
            .put("maxMm",arr(obb.maxMm))
        root.put("obb",obbJson)
        root.put("surfaceAreaMm2",surfaceAreaMm2)
        root.put("volumeMm3",volumeMm3 ?: JSONObject.NULL)
        root.put("planes",JSONArray().also{array->
            planes.forEach{plane->
                val relations=JSONArray();plane.relations.forEach{relations.put(it)}
                array.put(JSONObject().put("normal",arr(plane.normal)).put("distanceMm",plane.distanceMm)
                    .put("areaMm2",plane.areaMm2).put("centerMm",arr(plane.centerMm)).put("relations",relations))
            }
        })
        root.put("sections",JSONArray().also{array->
            sections.forEach{section->
                val polylines=JSONArray()
                section.polylines.forEach{line->
                    val pts=JSONArray();line.pts.forEach{pts.put(arr(it))}
                    polylines.put(JSONObject().put("closed",line.closed).put("pts",pts))
                }
                array.put(JSONObject().put("axis",section.axis).put("offsetMm",section.offsetMm).put("polylines",polylines))
            }
        })
        root.put("holes",JSONArray().also{array->
            holes.forEach{hole->array.put(JSONObject().put("centerMm",arr(hole.centerMm)).put("axis",arr(hole.axis))
                .put("diameterMm",hole.diameterMm).put("type",hole.type).put("rmsMm",hole.rmsMm))}
        })
        return root
    }
    companion object { private fun arr(a:DoubleArray)=JSONArray().also{array->a.forEach{array.put(it)}} }
}

object GeometryAnalyzer {
    fun analyze(m:Mesh):Analysis {
        val n=m.vertexCount;val points=ArrayList<DoubleArray>(n);val aabbMin=doubleArrayOf(Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY);val aabbMax=doubleArrayOf(Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY)
        for(i in 0 until n){val p=i*3;val q=doubleArrayOf(m.vertices[p]*1000.0,-m.vertices[p+2]*1000.0,m.vertices[p+1]*1000.0);points.add(q);for(k in 0..2){aabbMin[k]=kotlin.math.min(aabbMin[k],q[k]);aabbMax[k]=kotlin.math.max(aabbMax[k],q[k])}}
        val center=DoubleArray(3);if(n>0)for(p in points)for(k in 0..2)center[k]+=p[k]/n
        if(n==0){for(k in 0..2){aabbMin[k]=0.0;aabbMax[k]=0.0};val identity=listOf(doubleArrayOf(1.0,0.0,0.0),doubleArrayOf(0.0,1.0,0.0),doubleArrayOf(0.0,0.0,1.0));return Analysis(Obb(center,identity,doubleArrayOf(0.0,0.0,0.0),aabbMin,aabbMax),emptyList(),emptyList(),emptyList(),0.0,0.0)}
        val cov=Array(3){DoubleArray(3)};for(p in points)for(i in 0..2)for(j in 0..2)cov[i][j]+=(p[i]-center[i])*(p[j]-center[j]);val axes=refineAxes(principalAxes(cov),points,center);val projMin=DoubleArray(3){Double.POSITIVE_INFINITY};val projMax=DoubleArray(3){Double.NEGATIVE_INFINITY};for(p in points)for(k in 0..2){var d=0.0;for(j in 0..2)d+=(p[j]-center[j])*axes[k][j];projMin[k]=min(projMin[k],d);projMax[k]=max(projMax[k],d)}
        val order=(0..2).sortedByDescending{projMax[it]-projMin[it]};val sortedAxes=order.map{axes[it]};val dims=DoubleArray(3){projMax[order[it]]-projMin[order[it]]};val obbCenter=center.copyOf();for(k in 0..2){val mid=(projMin[order[k]]+projMax[order[k]])*0.5;for(j in 0..2)obbCenter[j]+=sortedAxes[k][j]*mid};val obb=Obb(obbCenter,sortedAxes,dims,aabbMin,aabbMax)
        var area=0.0;var signedVol=0.0;val edges=HashMap<Long,Int>();for(t in 0 until m.triangleCount){val ia=m.indices[t*3];val ib=m.indices[t*3+1];val ic=m.indices[t*3+2];val a=points.getOrNull(ia)?:continue;val b=points.getOrNull(ib)?:continue;val c=points.getOrNull(ic)?:continue;val ux=b[0]-a[0];val uy=b[1]-a[1];val uz=b[2]-a[2];val vx=c[0]-a[0];val vy=c[1]-a[1];val vz=c[2]-a[2];val nx=uy*vz-uz*vy;val ny=uz*vx-ux*vz;val nz=ux*vy-uy*vx;area+=sqrt(nx*nx+ny*ny+nz*nz)*0.5;signedVol+=(a[0]*(b[1]*c[2]-b[2]*c[1])+a[1]*(b[2]*c[0]-b[0]*c[2])+a[2]*(b[0]*c[1]-b[1]*c[0]))/6.0
            for(k in 0..2){val x=m.indices[t*3+k];val y=m.indices[t*3+(k+1)%3];val key=((min(x,y).toLong()) shl 32) or (max(x,y).toLong() and 0xffffffffL);edges[key]=(edges[key]?:0)+1}}
        val volume=if(edges.values.all{it==2})abs(signedVol) else null
        val sections=makeSections(points,m,obb,projMin,projMax);val holes=fitHoles(sections,obb);return Analysis(obb,findPlanes(points,m,area),sections,holes,area,volume)
    }
    /** Tìm trục (trong 3 trục PCA) cho hộp bao thể tích nhỏ nhất khi xoay quanh nó 0..90°. */
    private fun refineAxes(ax:List<DoubleArray>,pts:List<DoubleArray>,c:DoubleArray):List<DoubleArray>{
        val step=max(1,pts.size/20000);var best=ax;var bestVol=boxVol(ax,pts,c,step)
        for(k in 0..2){val n=ax[k];val u=ax[(k+1)%3];val v=ax[(k+2)%3]
            for(deg in 1 until 90){val a=Math.toRadians(deg.toDouble());val ca=cos(a);val sa=sin(a)
                val u2=DoubleArray(3){u[it]*ca+v[it]*sa};val v2=DoubleArray(3){v[it]*ca-u[it]*sa};val cand=listOf(n,u2,v2)
                val vol=boxVol(cand,pts,c,step);if(vol<bestVol*0.999){bestVol=vol;best=cand}}}
        return best}
    private fun boxVol(ax:List<DoubleArray>,pts:List<DoubleArray>,c:DoubleArray,step:Int):Double{var vol=1.0;for(a in ax){var lo=Double.MAX_VALUE;var hi=-Double.MAX_VALUE;var i=0;while(i<pts.size){val p=pts[i];val d=(p[0]-c[0])*a[0]+(p[1]-c[1])*a[1]+(p[2]-c[2])*a[2];if(d<lo)lo=d;if(d>hi)hi=d;i+=step};vol*=max(1e-6,hi-lo)};return vol}
    private fun principalAxes(c:Array<DoubleArray>):List<DoubleArray>{val a=Array(3){c[it].copyOf()};val v=Array(3){DoubleArray(3)};for(i in 0..2)v[i][i]=1.0;repeat(32){var p=0;var q=1;var biggest=abs(a[0][1]);for(i in 0..2)for(j in i+1..2)if(abs(a[i][j])>biggest){p=i;q=j;biggest=abs(a[i][j])};if(biggest<1e-10)return@repeat;val phi=0.5*atan2(2*a[p][q],a[q][q]-a[p][p]);val cs=cos(phi);val sn=sin(phi);for(k in 0..2){val x=a[k][p];val y=a[k][q];a[k][p]=cs*x-sn*y;a[k][q]=sn*x+cs*y};for(k in 0..2){val x=a[p][k];val y=a[q][k];a[p][k]=cs*x-sn*y;a[q][k]=sn*x+cs*y};for(k in 0..2){val x=v[k][p];val y=v[k][q];v[k][p]=cs*x-sn*y;v[k][q]=sn*x+cs*y}};return (0..2).sortedByDescending{a[it][it]}.map{i->doubleArrayOf(v[0][i],v[1][i],v[2][i])} }
    private fun makeSections(points:List<DoubleArray>,m:Mesh,o:Obb,pmin:DoubleArray,pmax:DoubleArray):List<Section>{val result=ArrayList<Section>();for(axis in 0..2)for(frac in doubleArrayOf(.25,.5,.75)){val offset=-o.dimensionsMm[axis]/2+o.dimensionsMm[axis]*frac;val segs=ArrayList<DoubleArray>();for(t in 0 until m.triangleCount){val ids=intArrayOf(m.indices[t*3],m.indices[t*3+1],m.indices[t*3+2]);val hits=ArrayList<DoubleArray>(2);for(k in 0..2){val a=points.getOrNull(ids[k])?:continue;val b=points.getOrNull(ids[(k+1)%3])?:continue;val da=dot(a,o.axes[axis])-dot(o.centerMm,o.axes[axis])-offset;val db=dot(b,o.axes[axis])-dot(o.centerMm,o.axes[axis])-offset;if((da<=0&&db>=0)||(da>=0&&db<=0)){if(abs(da-db)>1e-10){val u=da/(da-db);if(u in 0.0..1.0){val p=DoubleArray(3){a[it]+u*(b[it]-a[it])};val coords=planeCoords(p,o,axis);if(hits.none{dist2(it,coords)<1e-8})hits.add(coords)}}}};if(hits.size==2)segs.add(doubleArrayOf(hits[0][0],hits[0][1],hits[1][0],hits[1][1]))};result.add(Section("XYZ"[axis].toString(),offset,stitch(segs)))};return result}
    private fun stitch(seg:List<DoubleArray>):List<Polyline2D>{val used=BooleanArray(seg.size);val out=ArrayList<Polyline2D>();for(i in seg.indices)if(!used[i]){used[i]=true;val pts=ArrayList<DoubleArray>();pts.add(doubleArrayOf(seg[i][0],seg[i][1]));pts.add(doubleArrayOf(seg[i][2],seg[i][3]));var changed=true;while(changed){changed=false;for(j in seg.indices)if(!used[j]){val s=seg[j];val last=pts.last();if(dist2(last,doubleArrayOf(s[0],s[1]))<1e-4){pts.add(doubleArrayOf(s[2],s[3]));used[j]=true;changed=true}else if(dist2(last,doubleArrayOf(s[2],s[3]))<1e-4){pts.add(doubleArrayOf(s[0],s[1]));used[j]=true;changed=true}}};val closed=pts.size>3&&dist2(pts.first(),pts.last())<1e-4;if(closed)pts.removeAt(pts.lastIndex);out.add(Polyline2D(pts,closed))};return out}
    private fun fitHoles(sections:List<Section>,o:Obb):List<HoleFit>{
        val out=ArrayList<HoleFit>()
        for(s in sections)for(poly in s.polylines)if(poly.closed&&poly.pts.size>=6){
            val pts=poly.pts;var sx=0.0;var sy=0.0;var sxx=0.0;var syy=0.0;var sxy=0.0;var sr=0.0;var sxr=0.0;var syr=0.0
            for(p in pts){val x=p[0];val y=p[1];val r=x*x+y*y;sx+=x;sy+=y;sxx+=x*x;syy+=y*y;sxy+=x*y;sr+=r;sxr+=x*r;syr+=y*r}
            val n=pts.size.toDouble();val mat=arrayOf(doubleArrayOf(sxx,sxy,sx),doubleArrayOf(sxy,syy,sy),doubleArrayOf(sx,sy,n));val rhs=doubleArrayOf(-sxr,-syr,-sr);val coeff=solve3(mat,rhs)?:continue
            val cx=-coeff[0]*0.5;val cy=-coeff[1]*0.5;val radius2=cx*cx+cy*cy-coeff[2];if(radius2<=0.0)continue;val radius=sqrt(radius2);var err=0.0
            for(p in pts)err+=(hypot(p[0]-cx,p[1]-cy)-radius).pow(2)/n
            val rms=sqrt(err);if(rms>=0.03*radius)continue
            val axisIdx="XYZ".indexOf(s.axis);if(axisIdx<0)continue;val ax=o.axes[axisIdx];val other=(0..2).filter{it!=axisIdx};val axisCoordinate=dot(o.centerMm,ax)+s.offsetMm
            val center=DoubleArray(3){k->ax[k]*axisCoordinate+o.axes[other[0]][k]*cx+o.axes[other[1]][k]*cy}
            var signed=0.0;for(i in pts.indices){val a=pts[i];val b=pts[(i+1)%pts.size];signed+=a[0]*b[1]-b[0]*a[1]}
            val bb=bbox(pts);val inner=s.polylines.any{q->q!==poly&&q.closed&&q.pts.size>=3&&bbox(q.pts).let{o2->o2[0]<bb[0]&&o2[1]<bb[1]&&o2[2]>bb[2]&&o2[3]>bb[3]}}
            out.add(HoleFit(center,ax,2.0*radius,if(inner)"hole" else "cylinder_or_boss",rms))
        }
        return out.distinctBy{h->"${h.centerMm.joinToString(","){String.format(Locale.US,"%.1f",it)}}:${(h.diameterMm/2).roundToInt()}"}
    }
    private fun solve3(a:Array<DoubleArray>,b:DoubleArray):DoubleArray?{val m=Array(3){i->DoubleArray(4){j->if(j<3)a[i][j] else b[i]}};for(c in 0..2){var p=c;for(r in c+1..2)if(abs(m[r][c])>abs(m[p][c]))p=r;if(abs(m[p][c])<1e-12)return null;val tmp=m[c];m[c]=m[p];m[p]=tmp;val d=m[c][c];for(j in c..3)m[c][j]/=d;for(r in 0..2)if(r!=c){val f=m[r][c];for(j in c..3)m[r][j]-=f*m[c][j]}};return doubleArrayOf(m[0][3],m[1][3],m[2][3])}
    private fun findPlanes(points:List<DoubleArray>,m:Mesh,totalArea:Double):List<PlaneFit>{val candidates=ArrayList<PlaneFit>();for(axis in 0..2)for(sign in doubleArrayOf(-1.0,1.0)){val n=doubleArrayOf(0.0,0.0,0.0);n[axis]=sign;val sorted=points.map{dot(it,n)}.sorted();if(sorted.isEmpty())continue;for(target in listOf(sorted.first(),sorted.last())){var a=0.0;val c=DoubleArray(3);for(t in 0 until m.triangleCount){val ia=m.indices[t*3];val ib=m.indices[t*3+1];val ic=m.indices[t*3+2];if(ia>=points.size||ib>=points.size||ic>=points.size)continue;val p=points[ia];val q=points[ib];val r=points[ic];if(abs(dot(p,n)-target)>1.0||abs(dot(q,n)-target)>1.0||abs(dot(r,n)-target)>1.0)continue;val ux=q[0]-p[0];val uy=q[1]-p[1];val uz=q[2]-p[2];val vx=r[0]-p[0];val vy=r[1]-p[1];val vz=r[2]-p[2];val ar=sqrt((uy*vz-uz*vy).pow(2)+(uz*vx-ux*vz).pow(2)+(ux*vy-uy*vx).pow(2))*0.5;a+=ar;for(k in 0..2)c[k]+=(p[k]+q[k]+r[k])/3*ar};if(a>=totalArea*.03){for(k in 0..2)c[k]/=a;candidates.add(PlaneFit(n,target,a,c,emptyList()))}}};val keep=candidates.sortedByDescending{it.areaMm2}.distinctBy{p->val i=p.normal.indexOfFirst{abs(it)>0.5};val sg=if(i>=0&&p.normal[i]<0)-1.0 else 1.0;"${p.normal.map{(it*sg).roundToInt()}}:${(p.distanceMm*sg).roundToInt()}"}.take(8);return keep.mapIndexed{i,p->p.copy(relations=keep.mapIndexedNotNull{j,q->if(j<=i)null else{val d=abs(dot(p.normal,q.normal));if(d>.98)"parallel:${j}" else if(d<.02)"perpendicular:${j}" else null}})} }
    private fun planeCoords(p:DoubleArray,o:Obb,axis:Int):DoubleArray{val other=(0..2).filter{it!=axis};return doubleArrayOf(dot(p,o.axes[other[0]]),dot(p,o.axes[other[1]]))}
    private fun bbox(p:List<DoubleArray>):DoubleArray{var a=Double.MAX_VALUE;var b=Double.MAX_VALUE;var c=-Double.MAX_VALUE;var d=-Double.MAX_VALUE;for(q in p){a=min(a,q[0]);b=min(b,q[1]);c=max(c,q[0]);d=max(d,q[1])};return doubleArrayOf(a,b,c,d)}
    private fun dot(a:DoubleArray,b:DoubleArray)=a[0]*b[0]+a[1]*b[1]+a[2]*b[2]
    private fun dist2(a:DoubleArray,b:DoubleArray)=(a[0]-b[0]).pow(2)+(a[1]-b[1]).pow(2)
}





