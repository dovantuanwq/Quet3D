package vn.tdh.quet3d.export

import vn.tdh.quet3d.mesh.Mesh
import vn.tdh.quet3d.analysis.Section
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.BufferedWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.sqrt

object Exporters {
    private fun coord(m:Mesh,i:Int):Triple<Float,Float,Float>{val p=i*3;return Triple(m.vertices[p]*1000f,-m.vertices[p+2]*1000f,m.vertices[p+1]*1000f)}
    private fun normal(m:Mesh,t:Int):Triple<Float,Float,Float>{val ns=m.normals;if(ns!=null){val p=m.indices[t*3]*3;val x=ns[p];val y=-ns[p+2];val z=ns[p+1];val l=sqrt(x*x+y*y+z*z);if(l>1e-15f)return Triple(x/l,y/l,z/l)};val a=coord(m,m.indices[t*3]);val b=coord(m,m.indices[t*3+1]);val c=coord(m,m.indices[t*3+2]);val ux=b.first-a.first;val uy=b.second-a.second;val uz=b.third-a.third;val vx=c.first-a.first;val vy=c.second-a.second;val vz=c.third-a.third;val x=uy*vz-uz*vy;val y=uz*vx-ux*vz;val z=ux*vy-uy*vx;val l=sqrt(x*x+y*y+z*z);return if(l>1e-15f)Triple(x/l,y/l,z/l)else Triple(0f,0f,0f)}
    private fun cadNormals(m:Mesh):FloatArray {
        val source=m.normals
        if(source!=null){val out=FloatArray(source.size);for(i in 0 until m.vertexCount){val p=i*3;out[p]=source[p];out[p+1]=-source[p+2];out[p+2]=source[p+1]};return out}
        val out=FloatArray(m.vertices.size)
        for(t in 0 until m.triangleCount){val ia=m.indices[t*3];val ib=m.indices[t*3+1];val ic=m.indices[t*3+2];val a=coord(m,ia);val b=coord(m,ib);val c=coord(m,ic);val ux=b.first-a.first;val uy=b.second-a.second;val uz=b.third-a.third;val vx=c.first-a.first;val vy=c.second-a.second;val vz=c.third-a.third;val nx=uy*vz-uz*vy;val ny=uz*vx-ux*vz;val nz=ux*vy-uy*vx;for(i in intArrayOf(ia,ib,ic)){val p=i*3;out[p]+=nx;out[p+1]+=ny;out[p+2]+=nz}}
        for(i in 0 until m.vertexCount){val p=i*3;val len=sqrt(out[p]*out[p]+out[p+1]*out[p+1]+out[p+2]*out[p+2]);if(len>1e-15f){out[p]/=len;out[p+1]/=len;out[p+2]/=len}}
        return out
    }
    fun writeStl(m:Mesh,out:OutputStream){val b=ByteBuffer.allocate(84).order(ByteOrder.LITTLE_ENDIAN);val title="Quet3D binary STL".toByteArray(Charsets.US_ASCII);System.arraycopy(title,0,b.array(),0,title.size);b.putInt(80,m.triangleCount);out.write(b.array());val tri=ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN);for(t in 0 until m.triangleCount){tri.clear();val n=normal(m,t);tri.putFloat(n.first).putFloat(n.second).putFloat(n.third);for(k in 0..2){val p=coord(m,m.indices[t*3+k]);tri.putFloat(p.first).putFloat(p.second).putFloat(p.third)};tri.putShort(0);out.write(tri.array())}}
    fun writeObj(m:Mesh,out:OutputStream){
        val w=BufferedWriter(OutputStreamWriter(out,Charsets.UTF_8))
        for(i in 0 until m.vertexCount){val p=coord(m,i);w.write(String.format(Locale.US,"v %.7f %.7f %.7f\n",p.first,p.second,p.third))}
        val normals=cadNormals(m)
        for(i in 0 until m.vertexCount){val p=i*3;w.write(String.format(Locale.US,"vn %.7f %.7f %.7f\n",normals[p],normals[p+1],normals[p+2]))}
        for(t in 0 until m.triangleCount){val a=m.indices[t*3]+1;val b=m.indices[t*3+1]+1;val c=m.indices[t*3+2]+1;w.write("f $a//$a $b//$b $c//$c\n")}
        w.flush()
    }
    fun writePly(m:Mesh,out:OutputStream){val color=m.colors!=null;val w=BufferedWriter(OutputStreamWriter(out,Charsets.US_ASCII));w.write("ply\nformat binary_little_endian 1.0\nelement vertex ${m.vertexCount}\nproperty float x\nproperty float y\nproperty float z\n");if(m.normals!=null)w.write("property float nx\nproperty float ny\nproperty float nz\n");if(color)w.write("property uchar red\nproperty uchar green\nproperty uchar blue\n");w.write("element face ${m.triangleCount}\nproperty list uchar int vertex_indices\nend_header\n");w.flush();val nrm=m.normals;val col=m.colors;val bb=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);for(i in 0 until m.vertexCount){bb.clear();val p=coord(m,i);bb.putFloat(p.first).putFloat(p.second).putFloat(p.third);if(nrm!=null){val q=i*3;bb.putFloat(nrm[q]).putFloat(-nrm[q+2]).putFloat(nrm[q+1])};if(col!=null){val q=i*3;bb.put(col[q]).put(col[q+1]).put(col[q+2])};out.write(bb.array(),0,bb.position())};val face=ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN);for(t in 0 until m.triangleCount){face.clear();face.put(3);face.putInt(m.indices[t*3]);face.putInt(m.indices[t*3+1]);face.putInt(m.indices[t*3+2]);out.write(face.array(),0,face.position())}}
    fun writeStepFaceted(m:Mesh,out:OutputStream,name:String){
        val e=ArrayList<String>()
        fun add(s:String):Int { e.add(s); return e.size }
        val app=add("APPLICATION_CONTEXT('automotive_design')")
        val productContext=add("PRODUCT_CONTEXT('',#$app,'mechanical')")
        val product=add("PRODUCT('${esc(name)}','${esc(name)}','',(#$productContext))")
        val formation=add("PRODUCT_DEFINITION_FORMATION('','',#$product)")
        val definitionContext=add("PRODUCT_DEFINITION_CONTEXT('part definition',#$app,'design')")
        val definition=add("PRODUCT_DEFINITION('design','',#$formation,#$definitionContext)")
        val shape=add("PRODUCT_DEFINITION_SHAPE('','',#$definition)")
        val points=IntArray(m.vertexCount)
        val pointMap=HashMap<String,Int>()
        for(i in 0 until m.vertexCount){
            val p=coord(m,i); val key="${p.first},${p.second},${p.third}"
            points[i]=pointMap.getOrPut(key){add("CARTESIAN_POINT('',(${f(p.first)},${f(p.second)},${f(p.third)}))")}
        }
        val faces=IntArray(m.triangleCount)
        for(t in 0 until m.triangleCount){
            val a=points[m.indices[t*3]]; val b=points[m.indices[t*3+1]]; val c=points[m.indices[t*3+2]]
            val loop=add("POLY_LOOP('',(#$a,#$b,#$c))")
            val bound=add("FACE_OUTER_BOUND('',#$loop,.T.)")
            faces[t]=add("FACE('',(#$bound))")
        }
        val shell=add("CLOSED_SHELL('',(${faces.joinToString(","){"#$it"}}))")
        val brep=add("FACETED_BREP('${esc(name)}',#$shell)")
        val length=add("( LENGTH_UNIT() NAMED_UNIT(*) SI_UNIT(.MILLI.,.METRE.) )")
        val angle=add("( PLANE_ANGLE_UNIT() NAMED_UNIT(*) SI_UNIT(\$,.RADIAN.) )")
        val solidAngle=add("( SOLID_ANGLE_UNIT() NAMED_UNIT(*) SI_UNIT(\$,.STERADIAN.) )")
        val uncertainty=add("UNCERTAINTY_MEASURE_WITH_UNIT(LENGTH_MEASURE(0.01),#$length,'distance_accuracy_value','')")
        val repContext=add("( GEOMETRIC_REPRESENTATION_CONTEXT(3) GLOBAL_UNCERTAINTY_ASSIGNED_CONTEXT((#$uncertainty)) GLOBAL_UNIT_ASSIGNED_CONTEXT((#$length,#$angle,#$solidAngle)) REPRESENTATION_CONTEXT('','') )")
        val representation=add("FACETED_BREP_SHAPE_REPRESENTATION('${esc(name)}',(#$brep),#$repContext)")
        add("SHAPE_DEFINITION_REPRESENTATION(#$shape,#$representation)")
        val w=BufferedWriter(OutputStreamWriter(out,Charsets.US_ASCII))
        w.write("ISO-10303-21;\nHEADER;\nFILE_DESCRIPTION(('Quet3D faceted mesh'),'2;1');\nFILE_NAME('${esc(name)}','2026-12-15T00:00:00',(''),(''),'Quet3D','Quet3D','');\nFILE_SCHEMA(('AUTOMOTIVE_DESIGN_CC2'));\nENDSEC;\nDATA;\n")
        for(i in e.indices)w.write("#${i+1}=${e[i]};\n")
        w.write("ENDSEC;\nEND-ISO-10303-21;\n");w.flush()
    }
    fun writeDxfSections(sections:List<Section>,out:OutputStream){val w=BufferedWriter(OutputStreamWriter(out,Charsets.US_ASCII));fun pair(a:String,b:String){w.write(a);w.write("\n");w.write(b);w.write("\n")};pair("0","SECTION");pair("2","HEADER");pair("0","ENDSEC");pair("0","SECTION");pair("2","ENTITIES");for(s in sections)for(poly in s.polylines){val layer="SEC_${s.axis}_${String.format(Locale.US,"%.2f",s.offsetMm)}";if(poly.pts.size<2)continue;pair("0","POLYLINE");pair("8",layer);pair("66","1");pair("70",if(poly.closed)"1" else "0");for(pt in poly.pts){if(pt.size<2)continue;pair("0","VERTEX");pair("8",layer);pair("10",String.format(Locale.US,"%.5f",pt[0]));pair("20",String.format(Locale.US,"%.5f",pt[1]));pair("30","0")};pair("0","SEQEND");pair("8",layer)};pair("0","ENDSEC");pair("0","EOF");w.flush()}
    private fun f(v:Float)=String.format(Locale.US,"%.4f",v)
    private fun esc(s:String)=s.replace("'","''")
}



