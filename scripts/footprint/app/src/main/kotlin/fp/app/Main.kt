package fp.app
class Main : android.app.Activity() {
    override fun onCreate(b: android.os.Bundle?) { super.onCreate(b); title = probe(intent.getIntExtra("n", 7), intent.getStringExtra("s") ?: "x") }
}
