package vn.tdh.quet3d.mesh

import kotlin.math.sqrt

/** Isosurface extraction over the signed TSDF grid. */
object MarchingCubes {
    private val cubeCorners = intArrayOf(0,1,1,0,0,1,1,0, 0,0,1,1,0,0,1,1, 0,0,0,0,1,1,1,1)
    private val tetra = intArrayOf(0,5,1,6, 0,1,2,6, 0,2,3,6, 0,3,7,6, 0,7,4,6, 0,4,5,6)
    private val tetEdges = intArrayOf(0,1,0,2,0,3,1,2,1,3,2,3)

    fun extract(tsdf: ShortArray, weight: ByteArray, n: Int, voxelSize: Float, origin: FloatArray, minWeight: Int = 1): Mesh {
        if(n<2 || tsdf.size<n*n*n || weight.size<n*n*n || origin.size<3 || voxelSize<=0f) return Mesh(FloatArray(0),IntArray(0))
        var vc=0;var ic=0;var vertices=FloatArray(4096*3);var indices=IntArray(8192*3)
        val edgeMap=HashMap<Long,Int>(8192);val cornerIdx=IntArray(8);val vals=FloatArray(8);val good=BooleanArray(8);val local=IntArray(6)
        fun addVertex(a:Int,b:Int):Int {
            val lo=minOf(a,b);val hi=maxOf(a,b);val key=(lo.toLong() shl 32) or (hi.toLong() and 0xffffffffL);val found=edgeMap[key];if(found!=null)return found
            if(vc*3+3>vertices.size)vertices=vertices.copyOf(vertices.size*2)
            val va=tsdf[lo].toFloat()/32767f;val vb=tsdf[hi].toFloat()/32767f;val den=va-vb;val t=if(kotlin.math.abs(den)<1e-9f)0.5f else (va/den).coerceIn(0f,1f)
            val ax=lo%n;val ay=(lo/n)%n;val az=lo/(n*n);val bx=hi%n;val by=(hi/n)%n;val bz=hi/(n*n);val p=vc*3
            vertices[p]=origin[0]+(ax+(bx-ax)*t+0.5f)*voxelSize;vertices[p+1]=origin[1]+(ay+(by-ay)*t+0.5f)*voxelSize;vertices[p+2]=origin[2]+(az+(bz-az)*t+0.5f)*voxelSize
            edgeMap[key]=vc;return vc++
        }
        fun ensureIndices(required:Int){if(required>indices.size)indices=indices.copyOf(maxOf(required,indices.size*2))}
        fun tri(a:Int,b:Int,c:Int,gx:Float,gy:Float,gz:Float) {
            if(a==b||b==c||a==c)return
            val ax=vertices[b*3]-vertices[a*3];val ay=vertices[b*3+1]-vertices[a*3+1];val az=vertices[b*3+2]-vertices[a*3+2];val bx=vertices[c*3]-vertices[a*3];val by=vertices[c*3+1]-vertices[a*3+1];val bz=vertices[c*3+2]-vertices[a*3+2];val nx=ay*bz-az*by;val ny=az*bx-ax*bz;val nz=ax*by-ay*bx
            ensureIndices(ic+3);if(nx*gx+ny*gy+nz*gz<0f){indices[ic++]=a;indices[ic++]=c;indices[ic++]=b}else{indices[ic++]=a;indices[ic++]=b;indices[ic++]=c}
        }
        val offsets=intArrayOf(0,1,n+1,n, n*n,n*n+1,n*n+n+1,n*n+n)
        val voxelCount=n*n*n
        for(z in 0 until n-1)for(y in 0 until n-1)for(x in 0 until n-1){val base=x+n*(y+n*z);var usable=true
            for(c in 0..7){val ix=base+offsets[c];cornerIdx[c]=ix;good[c]=(weight[ix].toInt() and 255)>=minWeight;if(!good[c])usable=false;vals[c]=tsdf[ix].toFloat()/32767f};if(!usable)continue
            var lo=1f;var hi=-1f;for(v in vals){if(v<lo)lo=v;if(v>hi)hi=v};if(lo>0f||hi<0f)continue
            // Approximate outward TSDF gradient at cube center (positive is free space).
            val gx=((vals[1]+vals[2]+vals[5]+vals[6])-(vals[0]+vals[3]+vals[4]+vals[7]))/(4f*voxelSize);val gy=((vals[2]+vals[3]+vals[6]+vals[7])-(vals[0]+vals[1]+vals[4]+vals[5]))/(4f*voxelSize);val gz=((vals[4]+vals[5]+vals[6]+vals[7])-(vals[0]+vals[1]+vals[2]+vals[3]))/(4f*voxelSize)
            for(t in 0 until 6){val tb=t*4;var count=0
                for(e in 0 until 6){val ea=tetra[tb+tetEdges[e*2]];val eb=tetra[tb+tetEdges[e*2+1]];if((vals[ea]<0f)!=(vals[eb]<0f)){local[count++]=addVertex(cornerIdx[ea],cornerIdx[eb])}}
                when(count){3->tri(local[0],local[1],local[2],gx,gy,gz);4->{tri(local[0],local[1],local[3],gx,gy,gz);tri(local[0],local[3],local[2],gx,gy,gz)}}
            }
        }
        val out=Mesh(vertices.copyOf(vc*3),indices.copyOf(ic));MeshOps.computeNormals(out);return out
    }
}


