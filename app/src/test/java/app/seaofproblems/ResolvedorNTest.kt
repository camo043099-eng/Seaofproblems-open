package app.seaofproblems

import org.junit.Assert.*
import org.junit.Test

class ResolvedorNTest {
    @Test fun analizaYParcheaFuncionDinamica() {
        val sample = """
            (function(g){
            g.d='a{b{split{'.split('{');
            Xz=function(a,b,c,e){var k=b^a;if(!(a>>2&30))a:{var l=c[g.d[k^4697]](g.d[k^4307]);try{var p=xf(k^1,n,Date)}catch(r){new Date(g.d[k^6932])}}};
            })(_yt_player);
        """.trimIndent()
        val spec = ResolvedorN.analizar(sample)
        assertNotNull(spec)
        assertEquals("Xz", spec!!.fn)
        assertEquals(4697, spec.xorSplit)
        assertEquals(4307, spec.xorEmpty)
        val patched = ResolvedorN.parchar(sample, spec)
        assertNotNull(patched)
        assertTrue(patched!!.contains("g.__sopSolveN=function(val)"))
        assertTrue(patched.contains("Xz(1,1^k1,val)"))
    }

    @Test fun reemplazaParametroNEnUrl() {
        val u = "https://rr1.googlevideo.com/videoplayback?expire=1&n=abc_123&sabr=1&sig=xyz"
        val r = ResolvedorN.reemplazarParamN(u, "abc_123", "nuevo_456")
        assertEquals("https://rr1.googlevideo.com/videoplayback?expire=1&n=nuevo_456&sabr=1&sig=xyz", r)
    }
}
