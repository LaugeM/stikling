package app.stikling.core.feeds

/** Work in decimal digits. A counted stock amount must not vanish when two large values almost cancel. */
internal object FeedScreenNumbers {
    private fun trim(s: String) = s.trimStart('0').ifEmpty { "0" }
    private fun cmp(a: String,b: String) = a.length.compareTo(b.length).takeIf { it!=0 } ?: a.compareTo(b)
    private fun add(a: String,b: String): String {
        var carry=0; val out=StringBuilder()
        for(i in 0 until maxOf(a.length,b.length)) {
            val n=(a.getOrNull(a.lastIndex-i)?.digitToInt() ?: 0)+(b.getOrNull(b.lastIndex-i)?.digitToInt() ?: 0)+carry
            out.append(n%10);carry=n/10
        }
        if(carry>0) out.append(carry)
        return trim(out.reverse().toString())
    }
    private fun sub(a: String,b: String): String {
        var borrow=0;val out=StringBuilder()
        for(i in a.indices) {
            var n=a[a.lastIndex-i].digitToInt()-(b.getOrNull(b.lastIndex-i)?.digitToInt() ?: 0)-borrow
            borrow=if(n<0) 1 else 0
            if(n<0)n+=10
            out.append(n)
        }
        check(borrow==0);return trim(out.reverse().toString())
    }
    private fun scale(s: String) = s.substringAfter('.',"").length
    private fun digits(s: String,k: Int) = trim(s.removePrefix("-").replace(".","")+"0".repeat(k-scale(s)))
    fun zeroOrLess(values: List<Pair<String,Boolean>>): Boolean {
        val scale=values.maxOfOrNull { scale(it.first) } ?: 0
        var plus="0";var minus="0"
        for((value,negate) in values) {
            if(value.startsWith("-") != negate) minus=add(minus,digits(value,scale)) else plus=add(plus,digits(value,scale))
        }
        return cmp(plus,minus)<=0
    }
    private fun mul(a: String,b: String): String {
        var result="0"
        for(c in a) {
            result=trim(result+"0")
            repeat(c.digitToInt()) { result=add(result,b) }
        }
        return result
    }
    private fun written(coefficient: String,scale: Int): String {
        if(scale==0) return coefficient
        val padded=coefficient.padStart(scale+1,'0')
        return (padded.dropLast(scale)+"."+padded.takeLast(scale)).trimEnd('0').trimEnd('.')
    }
    /** Round the exact ratio for the presented quantity; do not use rounded display values as saved doses. */
    fun ratio(a: String,b: String,denominator: String,shift: Int,places: Int): String {
        require(!denominator.startsWith('-') && denominator!="0" && places in 0..28)
        val power=scale(denominator)-scale(a)-scale(b)+shift+places
        val num=mul(digits(a,scale(a)),digits(b,scale(b)))+"0".repeat(maxOf(0,power))
        val den=digits(denominator,scale(denominator))+"0".repeat(maxOf(0,-power))
        var rem="0";val result=StringBuilder()
        for(digit in num) {
            rem=trim(rem+digit);var q=0
            while(cmp(rem,den)>=0) { rem=sub(rem,den);q++ }
            result.append(q)
        }
        var whole=trim(result.toString())
        if(cmp(add(rem,rem),den)>=0) whole=add(whole,"1")
        return (if(a.startsWith('-')!=b.startsWith('-') && whole!="0") "-" else "")+written(whole,places)
    }
}
