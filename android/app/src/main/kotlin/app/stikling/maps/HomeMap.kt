package app.stikling.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.core.storage.webField
import kotlinx.serialization.json.*

@Composable
internal fun HomeMap(active:ActiveRecords, revision:Long, plant:String?=null, cutting:String?=null, room:String?=null,
    back:()->Unit, open:(MapLink)->Unit) =
    OpenMaps(active,"home|$room|$plant|$cutting",revision,false,back){_,book->HomeView(active,book,plant,cutting,room,back,open)}

@Composable
internal fun HomeView(active:ActiveRecords,book:MapBook,plant:String?=null,cutting:String?=null,room:String?=null,
    back:()->Unit,open:(MapLink)->Unit){
        val home=remember(book){book.home()}
        var turn by rememberSaveable{mutableIntStateOf(0)};var flat by rememberSaveable{mutableStateOf(false)}
        var redirected by rememberSaveable{mutableStateOf(false)}
        val subject=book.items.find{it.id==(plant?:cutting)};val found=book.room(subject?.at)?.takeUnless{it.left}
        fun roomLink(id:String)=MapLink.Room(id,subject?.takeIf{found?.id==id}?.id)
        LaunchedEffect(home.size){if(home.size==1&&!redirected){redirected=true;open(MapLink.Room(home.single().at.id,plant?:cutting))}}
        MapPage {
            Action(stringResource(R.string.back),go=back);MapHeading(stringResource(R.string.map_home_title))
            if(home.isEmpty()){Text(stringResource(R.string.map_home_no_rooms));if(canAddMapRoom(active))Action(stringResource(R.string.map_home_add_rooms)){open(MapLink.Place(null))}}
            else {
                val arranged=book.rooms.filterNot{it.left}.count{r->(r.stored.webField("homeRow") as? JsonPrimitive)?.intOrNull!=null&&(r.stored.webField("homeColumn") as? JsonPrimitive)?.intOrNull!=null}
                if(arranged<home.size)Text(stringResource(if(arranged==0)R.string.map_guess else R.string.map_home_some_guessed))
                MapDrawing(home.maxOf{it.box.x+it.box.width},home.maxOf{it.box.y+it.box.depth},.5,homeTiles(book,home),
                    if(flat)DrawingView.Flat else DrawingView.Angled,turn,subject?.takeIf{found!=null}?.id?:room,stringResource(R.string.map_home_row_detail)){id->
                        val tapped=book.items.find{it.id==id};val owner=book.room(tapped?.at)
                        open(if(tapped!=null&&owner!=null)MapLink.Room(owner.id,tapped.id)else roomLink(id))
                    }
                Action(stringResource(if(flat)R.string.map_view3_d else R.string.map_view_flat)){flat=!flat}
                Action(stringResource(R.string.map_turn)){turn=(turn+1)%4}
                if(subject!=null){if(found!=null){
                    Text(stringResource(R.string.map_home_is_in,subject.name,listOfNotNull(found.name,book.place(subject.at.orEmpty())?.takeIf{it.id!=found.id}?.name).joinToString(" / ")))
                    Action(stringResource(R.string.map_home_show_in_room)){open(roomLink(found.id))}
                }else Notice(stringResource(R.string.map_home_not_in,subject.name))}
                if(active.canEdit)Action(stringResource(R.string.map_home_edit_title)){open(MapLink.ArrangeHome)}
                MapHeading(stringResource(R.string.map_home_list_heading))
                home.forEach{r->val p=book.place(r.at.id)!!;val items=book.items.filter{book.room(it.at)?.id==p.id}
                    Action(p.name){open(roomLink(p.id))}
                    Text(stringResource(R.string.map_spot_counts,items.count{!it.cutting},items.count{it.cutting}))
                }
            }
        }
    }
