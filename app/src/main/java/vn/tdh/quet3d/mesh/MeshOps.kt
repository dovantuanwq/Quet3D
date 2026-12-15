package vn.tdh.quet3d.mesh

import kotlin.math.floor
import kotlin.math.sqrt

object MeshOps {
    fun keepLargestComponents(m: Mesh, minFraction: Float = 0.05f): Mesh {
        val tc=m.triangleCount; if(tc==0) return Mesh(FloatArray(0),IntArray(0))
        val parent=IntArray(tc){it}; val rank=ByteArray(tc)
        fun root(a0:Int):Int { var a=a0; while(parent[a]!=a){parent[a]=parent[parent[a]];a=parent[a]};return a }
        val map=HashMap<Long,Int>(tc*2)
        for(t in 0 until tc) for(k in 0..2){ val a=m.indices[t*3+k]; val b=m.indices[t*3+(k+1)%3]; val lo=minOf(a,b);val hi=maxOf(a,b);val key=(lo.toLong() shl 32) or (hi.toLong() and 0xffffffffL); val prev=map.putIfAbsent(key,t); if(prev!=null){var x=root(t);var y=root(prev);if(x!=y){if(rank[x]<rank[y]){val z=x;x=y;y=z};parent[y]=x;if(rank[x]==rank[y])rank[x]=(rank[x]+1).toByte()}} }
        val counts=HashMap<Int,Int>();for(t in 0 until tc){val r=root(t);counts[r]=(counts[r]?:0)+1};val largest=counts.values.maxOrNull()?:0;val threshold=(tc*minFraction).toInt()
        val minCount=maxOf(1, (largest*minFraction.coerceAtLeast(0f)).toInt());val keep=BooleanArray(tc){(counts[root(it)]?:0) >= minCount}; return subset(m,keep)
    }
    fun removeBelowPlane(m:Mesh,planeY:Float,margin:Float):Mesh { val keep=BooleanArray(m.triangleCount);val cut=planeY+margin;for(t in keep.indices){val a=m.indices[t*3]*3;val b=m.indices[t*3+1]*3;val c=m.indices[t*3+2]*3;keep[t]=!(m.vertices[a+1]<cut&&m.vertices[b+1]<cut&&m.vertices[c+1]<cut)};return subset(m,keep) }
    fun smoothTaubin(m:Mesh,iterations:Int=3):Mesh {
        val v=m.vertices.copyOf(); val n=m.vertexCount
        if(n==0) return Mesh(v,m.indices.copyOf(),m.normals?.copyOf(),m.colors?.copyOf())
        val sum=FloatArray(v.size); val cnt=IntArray(n); val idx=m.indices
        // khoá đỉnh nằm trên biên hở (cạnh chỉ thuộc 1 tam giác) để không bị co vào trong
        val edgeCount=HashMap<Long,Int>(idx.size)
        run { var t=0; while(t<idx.size){ for(k in 0..2){ val a=idx[t+k]; val b=idx[t+(k+1)%3]; val key=(minOf(a,b).toLong() shl 32) or (maxOf(a,b).toLong() and 0xffffffffL); edgeCount[key]=(edgeCount[key]?:0)+1 }; t+=3 } }
        val locked=BooleanArray(n)
        for((key,c) in edgeCount) if(c==1){ locked[(key ushr 32).toInt()]=true; locked[(key and 0xffffffffL).toInt()]=true }
        for(it in 0 until iterations) for(lambda in floatArrayOf(0.5f,-0.53f)) {
            java.util.Arrays.fill(sum,0f); java.util.Arrays.fill(cnt,0)
            var t=0
            while(t<idx.size){
                for(k in 0..2){ val a=idx[t+k]; val b=idx[t+(k+1)%3]
                    sum[a*3]+=v[b*3]; sum[a*3+1]+=v[b*3+1]; sum[a*3+2]+=v[b*3+2]; cnt[a]++
                    sum[b*3]+=v[a*3]; sum[b*3+1]+=v[a*3+1]; sum[b*3+2]+=v[a*3+2]; cnt[b]++ }
                t+=3
            }
            for(i in 0 until n){ val c=cnt[i]; if(c==0||locked[i]) continue; val q=i*3
                v[q]+=lambda*(sum[q]/c-v[q]); v[q+1]+=lambda*(sum[q+1]/c-v[q+1]); v[q+2]+=lambda*(sum[q+2]/c-v[q+2]) }
        }
        return Mesh(v,m.indices.copyOf(),null,m.colors?.copyOf()).also{computeNormals(it)}
    }
    fun decimateClustering(m:Mesh,cellSize:Float):Mesh { if(cellSize<=0f||m.vertexCount==0)return m;val map=HashMap<String,Int>();val sums=ArrayList<FloatArray>();val counts=ArrayList<Int>();val remap=IntArray(m.vertexCount);for(i in 0 until m.vertexCount){val p=i*3;val gx=floor(m.vertices[p]/cellSize).toInt();val gy=floor(m.vertices[p+1]/cellSize).toInt();val gz=floor(m.vertices[p+2]/cellSize).toInt();val key="$gx,$gy,$gz";var id=map[key];if(id==null){id=sums.size;map[key]=id;sums.add(floatArrayOf(0f,0f,0f));counts.add(0)};remap[i]=id;val s=sums[id];s[0]+=m.vertices[p];s[1]+=m.vertices[p+1];s[2]+=m.vertices[p+2];counts[id]=counts[id]+1}
        val idx=ArrayList<Int>();for(t in 0 until m.triangleCount){val a=remap[m.indices[t*3]];val b=remap[m.indices[t*3+1]];val c=remap[m.indices[t*3+2]];if(a!=b&&b!=c&&c!=a){idx.add(a);idx.add(b);idx.add(c)}};val v=FloatArray(sums.size*3);for(i in sums.indices)for(k in 0..2)v[i*3+k]=sums[i][k]/counts[i];return Mesh(v,idx.toIntArray()).also{computeNormals(it)} }
    fun computeNormals(m:Mesh) { val n=FloatArray(m.vertices.size);for(t in 0 until m.triangleCount){val ia=m.indices[t*3]*3;val ib=m.indices[t*3+1]*3;val ic=m.indices[t*3+2]*3;val ax=m.vertices[ib]-m.vertices[ia];val ay=m.vertices[ib+1]-m.vertices[ia+1];val az=m.vertices[ib+2]-m.vertices[ia+2];val bx=m.vertices[ic]-m.vertices[ia];val by=m.vertices[ic+1]-m.vertices[ia+1];val bz=m.vertices[ic+2]-m.vertices[ia+2];val x=ay*bz-az*by;val y=az*bx-ax*bz;val z=ax*by-ay*bx;n[ia]+=x;n[ia+1]+=y;n[ia+2]+=z;n[ib]+=x;n[ib+1]+=y;n[ib+2]+=z;n[ic]+=x;n[ic+1]+=y;n[ic+2]+=z};for(i in 0 until m.vertexCount){val p=i*3;val l=sqrt(n[p]*n[p]+n[p+1]*n[p+1]+n[p+2]*n[p+2]);if(l>1e-20f){n[p]/=l;n[p+1]/=l;n[p+2]/=l}};m.normals=n }
    private fun subset(m:Mesh,keep:BooleanArray):Mesh { val ids=ArrayList<Int>();for(t in keep.indices)if(keep[t])for(k in 0..2)ids.add(m.indices[t*3+k]);val rem=HashMap<Int,Int>();val vv=FloatArray(ids.distinct().size*3);val nn=m.normals?.let{FloatArray(vv.size)};val cc=m.colors?.let{ByteArray(vv.size)};val out=IntArray(ids.size);var count=0;for(j in ids.indices){val old=ids[j];var ni=rem[old];if(ni==null){ni=count++;rem[old]=ni;System.arraycopy(m.vertices,old*3,vv,ni*3,3);if(nn!=null)System.arraycopy(m.normals!!,old*3,nn,ni*3,3);if(cc!=null)System.arraycopy(m.colors!!,old*3,cc,ni*3,3)};out[j]=ni};return Mesh(vv,out,nn,cc) }
}



