package pro.noodle.cinema

import org.json.JSONObject
import pro.noodle.cinema.core.net.HttpFetcher
import pro.noodle.cinema.core.net.HttpResponse

fun fixture(name: String): String =
    object {}.javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!.readBytes().toString(Charsets.UTF_8)

/** Builds a page shaped like a Next.js SSR page: HTML cards + RSC push chunks. */
fun nextPage(anchors: String, vararg rscChunks: String): String =
    "<html><body><main>$anchors</main>" + rscChunks.joinToString("") { "<script>self.__next_f.push([1,${JSONObject.quote(it)}])</script>" } + "</body></html>"

class FakeFetcher(private val routes: Map<String, String>) : HttpFetcher {
    val requested = mutableListOf<String>()
    override suspend fun get(url: String, accept: String): HttpResponse {
        requested += url
        val body = routes[url] ?: throw pro.noodle.cinema.core.net.AdapterException(
            pro.noodle.cinema.adapters.contract.AdapterError.SourceUnavailable("no route $url", 404))
        return HttpResponse(url, 200, "text/html", body)
    }
}

const val KB_LIST_RSC = """0:{"queries":[{"state":{"data":{"items":[{"slug":"carousel-only-2026","kind":"movie","title":"Carousel","releaseYear":2026}]}}},{"state":{"data":{"items":[
{"slug":"1-1-2011","kind":"movie","title":"1+1","originalTitle":"Intouchables","releaseYear":2011,"posterUrl":"https://kinobox.io/api/img/tmdb/w342/a.jpg","imdbRating":8.5,"contentKey":"tmdb_movie:77338"},
{"slug":"rik-i-morti-2013","kind":"tv","title":"Рик и Морти","originalTitle":"Rick and Morty","releaseYear":2013,"posterUrl":"https://kinobox.io/api/img/tmdb/w342/b.jpg","imdbRating":9.0,"contentKey":"tmdb_tv:60625"},
{"slug":"bez-nazvaniya-2026","kind":"tv","title":"","originalTitle":"Untitled","releaseYear":2026,"posterUrl":null,"imdbRating":null,"contentKey":"tmdb_tv:1"}],
"page":2,"pageSize":24,"total":60}}}]}"""

val KB_LIST_HTML = nextPage(
    """<a href="/movie/1-1-2011"><img srcset="/_next/image?url=https%3A%2F%2Fkinobox.io%2Fapi%2Fimg%2Ftmdb%2Fw342%2Fa.jpg&w=96 96w"></a>
       <a href="/tv/rik-i-morti-2013">Рик и Морти</a><a href="/tv/bez-nazvaniya-2026"></a>
       <a href="/movie/1-1-2011">dup</a><a href="/genre/drama">Драма</a><a href="/movies?page=3">3</a>""",
    KB_LIST_RSC,
)

const val KB_TV_RSC = """6:{"state":{"mutations":[],"queries":[{"data":{"content":{"id":9,"slug":"rik-i-morti-2013","kind":"tv","title":"Рик и Морти","originalTitle":"Rick and Morty","description":"Морти и его дедушка Рик.","releaseYear":2013,"runtime":23,"genres":[{"slug":"komediya","name":"комедия"},{"slug":"fantastika","name":"фантастика"}],"countries":[{"slug":"ssha","name":"США"}],"kpRating":8.8,"imdbRating":9,"ageRating":"18+","tmdbId":60625,"contentKey":"tmdb_tv:60625","images":[{"kind":"poster","url":"https://kinobox.io/api/img/tmdb/w780/p.jpg"},{"kind":"backdrop","url":"https://kinobox.io/api/img/tmdb/w1280/bd.jpg"}],"credits":[{"slug":"dan-harmon","name":"Дэн Хармон","role":"writer","order":1},{"slug":"justin","name":"Джастин Ройланд","role":"actor","character":"Рик","order":2}],"playbackSources":[{"provider":"vibix","embed":{"kind":"widget"},"quality":"FullHD","voiceovers":["ColdFilm","","RuDub"]}],"seasons":[{"number":1,"name":"Сезон 1","airDate":"2013-12-02","episodeCount":11,"playableCount":11},{"number":2,"name":"Сезон 2","airDate":"2015-07-26","episodeCount":10,"playableCount":10}],"indexable":true},"backdrop":"https://kinobox.io/api/img/tmdb/w1280/bd.jpg","trailerKey":"POdJuFbF68A","initialSeason":{"number":2,"name":"Сезон 2","airDate":"2015-07-26","episodes":[{"number":1,"name":"Рик-потенциал","airDate":"2015-07-26","runtime":22,"stillUrl":"https://kinobox.io/api/img/tmdb/w500/s.jpg","playback":[{"provider":"vibix","voiceover":"ColdFilm"}]},{"number":2,"name":"","airDate":"2015-08-02","runtime":22,"playback":[]}]}}}]}}"""
